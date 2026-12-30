/*
 * XiaoPangDownloader (小庞下载器) - Windows Desktop Edition
 * Copyright (C) 2026 CYQawa and contributors
 *
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

using System.Buffers.Binary;
using System.Text;
using System.Xml.Linq;
using XiaoPang.Core.Douyin;
using XiaoPang.Core.Downloads;
using XiaoPang.Core.Platforms;
using Xunit;

namespace XiaoPang.Core.Tests;

public sealed class R26DesktopMediaHardeningTests : IDisposable
{
    private readonly string _tempRoot = Path.Combine(
        Path.GetTempPath(),
        $"xp_r26_hardening_{Guid.NewGuid():N}");

    public R26DesktopMediaHardeningTests()
    {
        Directory.CreateDirectory(_tempRoot);
    }

    public void Dispose()
    {
        try
        {
            if (Directory.Exists(_tempRoot))
            {
                Directory.Delete(_tempRoot, recursive: true);
            }
        }
        catch
        {
            // best-effort test cleanup
        }
    }

    // ---- 1. Pixiv Ugoira local motion trust boundary ----

    [Fact]
    public async Task PixivUgoiraTrustedLocalMotion_AllowsOnlyPage1InCacheDirWithRealVideoAndEmptyMotionUrl()
    {
        var cacheDir = Path.Combine(_tempRoot, "preview-cache");
        var siblingDir = Path.Combine(_tempRoot, "preview-cache-evil");
        Directory.CreateDirectory(cacheDir);
        Directory.CreateDirectory(siblingDir);

        var realVideoBytes = R24DualPlatformFixesTests.BuildMinimalIsoBmffContainer(
            "isom", ["iso2", "avc1"], "vide");
        var ugoira100Path = Path.Combine(cacheDir, AudioMediaGuard.BuildPixivUgoiraCacheFileName("11889900"));
        var ugoira200Path = Path.Combine(cacheDir, AudioMediaGuard.BuildPixivUgoiraCacheFileName("22990011"));
        await File.WriteAllBytesAsync(ugoira100Path, realVideoBytes);
        await File.WriteAllBytesAsync(ugoira200Path, realVideoBytes);

        // Allowed: Pixiv, page 1, empty MotionUrl, exact matching workId cache file inside previewCacheDir, valid video
        var resolved = AudioMediaGuard.ResolveTrustedLocalMotionFile(
            GalleryPlatform.Pixiv,
            workId: "11889900",
            pageIndex: 1,
            motionUrl: string.Empty,
            candidatePath: ugoira100Path,
            previewCacheDir: cacheDir);
        Assert.Equal(Path.GetFullPath(ugoira100Path), resolved);

        // Rejected: pageIndex != 1 (page 2, page 0, negative)
        Assert.Null(AudioMediaGuard.ResolveTrustedLocalMotionFile(
            GalleryPlatform.Pixiv, "11889900", pageIndex: 2, string.Empty, ugoira100Path, cacheDir));
        Assert.Null(AudioMediaGuard.ResolveTrustedLocalMotionFile(
            GalleryPlatform.Pixiv, "11889900", pageIndex: 0, string.Empty, ugoira100Path, cacheDir));
        Assert.Null(AudioMediaGuard.ResolveTrustedLocalMotionFile(
            GalleryPlatform.Pixiv, "11889900", pageIndex: -1, string.Empty, ugoira100Path, cacheDir));

        // Rejected: non-Pixiv platforms with empty MotionUrl
        foreach (var otherPlatform in new[]
                 {
                     GalleryPlatform.Douyin,
                     GalleryPlatform.Xiaohongshu,
                     GalleryPlatform.Weibo,
                     GalleryPlatform.Kuaishou,
                     GalleryPlatform.X
                 })
        {
            Assert.Null(AudioMediaGuard.ResolveTrustedLocalMotionFile(
                otherPlatform, "11889900", pageIndex: 1, string.Empty, ugoira100Path, cacheDir));
        }

        // Rejected: cross-work reuse (workId 22990011 pointing to workId 11889900's Ugoira file)
        Assert.Null(AudioMediaGuard.ResolveTrustedLocalMotionFile(
            GalleryPlatform.Pixiv, "22990011", pageIndex: 1, string.Empty, ugoira100Path, cacheDir));

        // Rejected: sibling prefix directory or parent traversal path outside previewCacheDir
        var outsideFile = Path.Combine(siblingDir, AudioMediaGuard.BuildPixivUgoiraCacheFileName("11889900"));
        await File.WriteAllBytesAsync(outsideFile, realVideoBytes);
        Assert.Null(AudioMediaGuard.ResolveTrustedLocalMotionFile(
            GalleryPlatform.Pixiv, "11889900", pageIndex: 1, string.Empty, outsideFile, cacheDir));

        var traversalPath = Path.Combine(cacheDir, "..", "preview-cache-evil", Path.GetFileName(ugoira100Path));
        Assert.Null(AudioMediaGuard.ResolveTrustedLocalMotionFile(
            GalleryPlatform.Pixiv, "11889900", pageIndex: 1, string.Empty, traversalPath, cacheDir));

        // Rejected: wrong filename inside previewCacheDir or non-empty MotionUrl pointing to Ugoira file
        var wrongNamedInCache = Path.Combine(cacheDir, "arbitrary.mp4");
        await File.WriteAllBytesAsync(wrongNamedInCache, realVideoBytes);
        Assert.Null(AudioMediaGuard.ResolveTrustedLocalMotionFile(
            GalleryPlatform.Pixiv, "11889900", pageIndex: 1, string.Empty, wrongNamedInCache, cacheDir));
        Assert.Null(AudioMediaGuard.ResolveTrustedLocalMotionFile(
            GalleryPlatform.Pixiv, "11889900", pageIndex: 1, "https://cdn.example.com/motion.mp4", ugoira100Path, cacheDir));

        // Rejected: punctuation/traversal-only invalid workId
        var fallbackNamed = Path.Combine(cacheDir, "pixiv_ugoira_ugoira.mp4");
        await File.WriteAllBytesAsync(fallbackNamed, realVideoBytes);
        Assert.Null(AudioMediaGuard.ResolveTrustedLocalMotionFile(
            GalleryPlatform.Pixiv, "...", pageIndex: 1, string.Empty, fallbackNamed, cacheDir));

        // Rejected: matching Pixiv Ugoira path whose content is audio / HTML / fake MP4 instead of real video
        var fakeUgoiraPath = Path.Combine(cacheDir, AudioMediaGuard.BuildPixivUgoiraCacheFileName("33445566"));
        var isomAudioOnly = R24DualPlatformFixesTests.BuildMinimalIsoBmffContainer("isom", ["iso2"], "soun");
        await File.WriteAllBytesAsync(fakeUgoiraPath, isomAudioOnly);
        Assert.Null(AudioMediaGuard.ResolveTrustedLocalMotionFile(
            GalleryPlatform.Pixiv, "33445566", pageIndex: 1, string.Empty, fakeUgoiraPath, cacheDir));

        // Allowed: URL-backed motion cache file when platform/work/page/url hash and real video track all match
        const string motionUrl = "https://cdn.example.com/live/clip.mp4?sig=abc";
        var urlCachePath = Path.Combine(
            cacheDir,
            AudioMediaGuard.BuildMotionCacheFileName(GalleryPlatform.Douyin, "778899", 2, motionUrl));
        await File.WriteAllBytesAsync(urlCachePath, realVideoBytes);
        Assert.Equal(
            Path.GetFullPath(urlCachePath),
            AudioMediaGuard.ResolveTrustedLocalMotionFile(
                GalleryPlatform.Douyin, "778899", 2, motionUrl, urlCachePath, cacheDir));
        Assert.Null(AudioMediaGuard.ResolveTrustedLocalMotionFile(
            GalleryPlatform.Douyin, "778899", 2, "https://cdn.example.com/live/bgm.m4a", urlCachePath, cacheDir));
    }

    // ---- 2. ISO-BMFF positive video/audio track verification & moov-at-end support ----

    [Fact]
    public async Task IsoBmffMotionValidator_RejectsGenericIsomAudioOnlyAvc1BrandOnlyAndTextVideMarkers()
    {
        // Generic isom / mp42 container with ONLY a soun track must NOT be treated as motion video
        var genericIsomSoun = R24DualPlatformFixesTests.BuildMinimalIsoBmffContainer(
            "isom", ["iso2", "mp41"], "soun");
        Assert.False(AudioMediaGuard.IsValidMotionVideoPayload(genericIsomSoun));

        var isomSounPath = Path.Combine(_tempRoot, "generic_isom_soun.mp4");
        await File.WriteAllBytesAsync(isomSounPath, genericIsomSoun);
        Assert.False(AudioMediaGuard.IsValidMotionVideoFile(isomSounPath));

        // Meanwhile generic isom with soun track and no vide track IS recognized as valid m4a audio
        var audioRes = AudioMediaGuard.ValidateAudioFile(isomSounPath, "application/octet-stream", "https://cdn.example.com/media");
        Assert.True(audioRes.IsValid);
        Assert.Equal("m4a", audioRes.DetectedExtension);

        // Only ftyp major/compat brand avc1 without a valid moov/trak/mdia/hdlr=vide track must NOT count
        var ftypAvc1Only = R24DualPlatformFixesTests.BuildFtypBox("avc1", "isom", "avc1", "mp42")
            .Concat(R24DualPlatformFixesTests.BuildIsoBox("mdat", new byte[64]))
            .ToArray();
        Assert.False(AudioMediaGuard.IsValidMotionVideoPayload(ftypAvc1Only));
        var ftypAvc1Path = Path.Combine(_tempRoot, "ftyp_avc1_only.mp4");
        await File.WriteAllBytesAsync(ftypAvc1Path, ftypAvc1Only);
        Assert.False(AudioMediaGuard.IsValidMotionVideoFile(ftypAvc1Path));

        // ftyp(isom, avc1) + empty moov + free/mdat/udta containing literal "vide" and "avc1" text must NOT count
        var fakeTextPayload = Encoding.ASCII.GetBytes("vide avc1 VideoHandler moov trak mdia hdlr vide");
        var fakeWithTextMarkers = R24DualPlatformFixesTests.BuildFtypBox("isom", "avc1")
            .Concat(R24DualPlatformFixesTests.BuildIsoBox("free", fakeTextPayload))
            .Concat(R24DualPlatformFixesTests.BuildIsoBox("moov", R24DualPlatformFixesTests.BuildIsoBox("udta", fakeTextPayload)))
            .Concat(R24DualPlatformFixesTests.BuildIsoBox("mdat", fakeTextPayload))
            .ToArray();
        Assert.False(AudioMediaGuard.IsValidMotionVideoPayload(fakeWithTextMarkers));
        var fakeMarkersPath = Path.Combine(_tempRoot, "fake_text_vide.mp4");
        await File.WriteAllBytesAsync(fakeMarkersPath, fakeWithTextMarkers);
        Assert.False(AudioMediaGuard.IsValidMotionVideoFile(fakeMarkersPath));
    }

    [Fact]
    public async Task IsoBmffMotionValidator_AcceptsMoovAtEndBeyond64KbAndExtended64BitMdatAndAsciiFreePadding()
    {
        // 1) Non-faststart MP4: ftyp + 180 KB mdat (> 64KB HeaderReadBytes) + trailing moov(vide)
        var ftyp = R24DualPlatformFixesTests.BuildFtypBox("isom", "iso2", "mp41");
        var largeMdat = R24DualPlatformFixesTests.BuildIsoBox("mdat", new byte[180 * 1024]);
        var trailingMoov = R24DualPlatformFixesTests.BuildMoovWithHandler("vide", "VideoHandler");
        var moovAtEndMp4 = ftyp.Concat(largeMdat).Concat(trailingMoov).ToArray();

        var moovAtEndPath = Path.Combine(_tempRoot, "moov_at_end.mp4");
        await File.WriteAllBytesAsync(moovAtEndPath, moovAtEndMp4);

        Assert.True(AudioMediaGuard.IsValidMotionVideoFile(moovAtEndPath));
        Assert.True(AudioMediaGuard.IsValidMotionVideoPayload(
            moovAtEndMp4.AsSpan(0, 65_536),
            moovAtEndMp4.AsSpan(moovAtEndMp4.Length - 65_536)));
        Assert.False(AudioMediaGuard.ValidateAudioFile(
            moovAtEndPath, "audio/mp4", "https://cdn.example.com/disguised.m4a").IsValid);

        // 2) 64-bit extended size (size32 == 1) mdat (> 64KB) + trailing moov(vide)
        var extMdatPayloadLen = 96 * 1024;
        var extMdatTotal = 16 + extMdatPayloadLen;
        var extMdat = new byte[extMdatTotal];
        BinaryPrimitives.WriteUInt32BigEndian(extMdat.AsSpan(0, 4), 1u);
        Encoding.ASCII.GetBytes("mdat").CopyTo(extMdat, 4);
        BinaryPrimitives.WriteUInt64BigEndian(extMdat.AsSpan(8, 8), (ulong)extMdatTotal);

        var ext64Path = Path.Combine(_tempRoot, "moov_at_end_ext64.mp4");
        await File.WriteAllBytesAsync(ext64Path, ftyp.Concat(extMdat).Concat(trailingMoov).ToArray());
        Assert.True(AudioMediaGuard.IsValidMotionVideoFile(ext64Path));
        Assert.False(AudioMediaGuard.ValidateAudioFile(
            ext64Path, "application/octet-stream", "https://cdn.example.com/disguised.mp3").IsValid);

        // 3) Valid MP4 whose first 256 bytes include printable ASCII encoder padding in free box
        var asciiFree = R24DualPlatformFixesTests.BuildIsoBox(
            "free",
            Encoding.ASCII.GetBytes(new string(' ', 300)));
        var paddedMp4 = ftyp.Concat(asciiFree).Concat(trailingMoov).ToArray();
        Assert.True(AudioMediaGuard.IsValidMotionVideoPayload(paddedMp4));
    }

    [Fact]
    public async Task M4aWithVideoKeywordsInMetadataAndHandlerName_IsAcceptedAsM4aAndNotMisjudgedAsVideo()
    {
        var metadataPayload = Encoding.UTF8.GetBytes(
            "title=Official Music Video 4K;comment=from video clip avc1 hev1 hvc1 vide qt  ;encoder=Lavf");
        var metaHdlr = R24DualPlatformFixesTests.BuildHdlrBox("mdir", "appl metadata video tag");
        var ilst = R24DualPlatformFixesTests.BuildIsoBox("ilst", metadataPayload);
        var meta = R24DualPlatformFixesTests.BuildIsoBox("meta", new byte[4], metaHdlr, ilst);
        var udta = R24DualPlatformFixesTests.BuildIsoBox("udta", meta);

        var ftyp = R24DualPlatformFixesTests.BuildFtypBox("M4A ", "isom", "mp42", "M4A ");
        var moov = R24DualPlatformFixesTests.BuildMoovWithHandler(
            "soun",
            handlerName: "SoundHandler (extracted from music video / vide)",
            extraMoovChildren: udta);
        var mdat = R24DualPlatformFixesTests.BuildIsoBox(
            "mdat",
            Encoding.ASCII.GetBytes("audio payload mentioning video vide avc1"));
        var m4aBytes = ftyp.Concat(moov).Concat(mdat).ToArray();

        var spanResult = AudioMediaGuard.ValidateAudioPayload(
            m4aBytes, "audio/mp4", "https://cdn.example.com/track.m4a");
        Assert.True(spanResult.IsValid, spanResult.RejectReason);
        Assert.Equal("m4a", spanResult.DetectedExtension);

        var m4aPath = Path.Combine(_tempRoot, "tagged_video_keyword.m4a");
        await File.WriteAllBytesAsync(m4aPath, m4aBytes);

        var fileResult = AudioMediaGuard.ValidateAudioFile(
            m4aPath, "audio/mp4", "https://cdn.example.com/track.m4a");
        Assert.True(fileResult.IsValid, fileResult.RejectReason);
        Assert.Equal("m4a", fileResult.DetectedExtension);
        Assert.False(AudioMediaGuard.IsValidMotionVideoFile(m4aPath));
    }

    // ---- 3. Audio container vs URL/MIME mismatch, atomic naming, collision safety & fake rejection ----

    [Fact]
    public async Task AudioSave_MismatchedContainerAndUrlSuffix_NamesByTrueFormatWithoutOverwriteOrTempResidue()
    {
        var outDir = Path.Combine(_tempRoot, "bgm_out");
        Directory.CreateDirectory(outDir);

        // Pre-existing bgm.m4a must never be overwritten when a .mp3 URL actually delivers M4A bytes
        var existingM4a = Path.Combine(outDir, "bgm.m4a");
        var sentinel = new byte[] { 0xDE, 0xAD, 0xBE, 0xEF };
        await File.WriteAllBytesAsync(existingM4a, sentinel);

        var realM4a = R24DualPlatformFixesTests.BuildMinimalIsoBmffContainer("isom", ["mp42"], "soun");
        var savedM4a = await SaveValidatedAudioAsync(
            outDir, "bgm", realM4a, "audio/mpeg", "https://cdn.example.com/audio/bgm.mp3");
        Assert.Equal("bgm (1).m4a", savedM4a.FileName);
        Assert.Equal(sentinel, await File.ReadAllBytesAsync(existingM4a));
        Assert.Equal(realM4a, await File.ReadAllBytesAsync(Path.Combine(outDir, savedM4a.FileName)));

        // FLAC bytes served from .mp3 URL with audio/mpeg MIME -> saved as .flac
        var realFlac = new byte[] { (byte)'f', (byte)'L', (byte)'a', (byte)'C', 0x00, 0x00, 0x00, 0x22, 0x10, 0x00, 0x10, 0x00 };
        var savedFlac = await SaveValidatedAudioAsync(
            outDir, "bgm", realFlac, "audio/mpeg", "https://cdn.example.com/audio/bgm.mp3");
        Assert.Equal("bgm.flac", savedFlac.FileName);

        // MP3 (two consecutive valid 417-byte MPEG-1 Layer III 128kbps 44.1kHz frames) served from .m4a URL -> saved as .mp3
        var twoFrameMp3 = BuildTwoSyncedMp3Frames();
        var savedMp3 = await SaveValidatedAudioAsync(
            outDir, "bgm", twoFrameMp3, "audio/mp4", "https://cdn.example.com/audio/bgm.m4a");
        Assert.Equal("bgm.mp3", savedMp3.FileName);

        // Ogg Vorbis served from .mp3 URL -> saved as .ogg
        var realOgg = Encoding.ASCII.GetBytes("OggS\0\x02\0\0\0\0\0\0\0\0\x01\0\0\0\0\0\0\0\x01\x1e\x01vorbis\0\0\0\0");
        var savedOgg = await SaveValidatedAudioAsync(
            outDir, "bgm", realOgg, "audio/mpeg", "https://cdn.example.com/audio/bgm.mp3");
        Assert.Equal("bgm.ogg", savedOgg.FileName);

        // WAV served from .m4a URL -> saved as .wav
        var realWav = Encoding.ASCII.GetBytes("RIFF\x24\0\0\0WAVEfmt \x10\0\0\0");
        var savedWav = await SaveValidatedAudioAsync(
            outDir, "bgm", realWav, "audio/mp4", "https://cdn.example.com/audio/bgm.m4a");
        Assert.Equal("bgm.wav", savedWav.FileName);

        // ADTS AAC served from .mp3 URL -> saved as .aac
        var realAdts = new byte[] { 0xFF, 0xF1, 0x50, 0x80, 0x02, 0x1F, 0xFC, 0x21, 0x00, 0x00 };
        var savedAdts = await SaveValidatedAudioAsync(
            outDir, "bgm", realAdts, "audio/mpeg", "https://cdn.example.com/audio/bgm.mp3");
        Assert.Equal("bgm.aac", savedAdts.FileName);

        // Zero temporary or placeholder files left behind
        Assert.Empty(Directory.GetFiles(outDir, "*.tmp"));
        Assert.Empty(Directory.GetFiles(outDir, "*.audio"));
    }

    [Fact]
    public async Task AudioSave_RejectsHttp200HtmlJsonVideoAndFalseMp3SyncWithoutOverwritingOrTempResidue()
    {
        var outDir = Path.Combine(_tempRoot, "bgm_reject");
        Directory.CreateDirectory(outDir);

        var existingMp3 = Path.Combine(outDir, "track.mp3");
        var existingM4a = Path.Combine(outDir, "track.m4a");
        var sentinelMp3 = new byte[] { 1, 3, 5, 7 };
        var sentinelM4a = new byte[] { 2, 4, 6, 8 };
        await File.WriteAllBytesAsync(existingMp3, sentinelMp3);
        await File.WriteAllBytesAsync(existingM4a, sentinelM4a);

        // 1) HTTP 200 HTML error/login page disguised with audio/mpeg or octet-stream
        var html200 = Encoding.UTF8.GetBytes("<!DOCTYPE html><html><head><title>200 OK Captcha</title></head><body>Please verify</body></html>");
        await Assert.ThrowsAsync<InvalidDataException>(() =>
            SaveValidatedAudioAsync(outDir, "track", html200, "audio/mpeg", "https://cdn.example.com/track.mp3"));

        // 2) HTTP 200 JSON error payload disguised with audio/mp4
        var json200 = Encoding.UTF8.GetBytes("{\"status_code\":200,\"msg\":\"url expired\"}");
        await Assert.ThrowsAsync<InvalidDataException>(() =>
            SaveValidatedAudioAsync(outDir, "track", json200, "audio/mp4", "https://cdn.example.com/track.m4a"));

        // 3) Disguised MP4 video (front moov)
        var frontVideo = R24DualPlatformFixesTests.BuildMinimalIsoBmffContainer("isom", ["mp42"], "vide");
        await Assert.ThrowsAsync<InvalidDataException>(() =>
            SaveValidatedAudioAsync(outDir, "track", frontVideo, "audio/mp4", "https://cdn.example.com/track.m4a"));

        // 4) Disguised MP4 video (moov at end after 150 KB mdat)
        var tailVideo = R24DualPlatformFixesTests.BuildFtypBox("isom", "mp42")
            .Concat(R24DualPlatformFixesTests.BuildIsoBox("mdat", new byte[150 * 1024]))
            .Concat(R24DualPlatformFixesTests.BuildMoovWithHandler("vide"))
            .ToArray();
        await Assert.ThrowsAsync<InvalidDataException>(() =>
            SaveValidatedAudioAsync(outDir, "track", tailVideo, "application/octet-stream", "https://cdn.example.com/track.m4a"));

        // 5) Single accidental 0xFF 0xFB header followed by non-synced random payload (> 1 frame)
        var fakeMp3Noise = new byte[600];
        fakeMp3Noise[0] = 0xFF;
        fakeMp3Noise[1] = 0xFB;
        fakeMp3Noise[2] = 0x90;
        fakeMp3Noise[3] = 0x64;
        for (int i = 4; i < fakeMp3Noise.Length; i++) fakeMp3Noise[i] = 0x55;
        await Assert.ThrowsAsync<InvalidDataException>(() =>
            SaveValidatedAudioAsync(outDir, "track", fakeMp3Noise, "audio/mpeg", "https://cdn.example.com/track.mp3"));

        // Existing files completely untouched, no placeholder or .tmp files left behind
        Assert.Equal(sentinelMp3, await File.ReadAllBytesAsync(existingMp3));
        Assert.Equal(sentinelM4a, await File.ReadAllBytesAsync(existingM4a));
        Assert.Equal(2, Directory.GetFiles(outDir).Length);
        Assert.Empty(Directory.GetFiles(outDir, "*.tmp"));
        Assert.Empty(Directory.GetFiles(outDir, "*.audio"));
    }

    // ---- 4. Windows Desktop 0.5.2 version metadata ----

    [Fact]
    public void DesktopCsproj_VersionIs053()
    {
        var dir = new DirectoryInfo(AppContext.BaseDirectory);
        string? csprojPath = null;
        while (dir is not null)
        {
            var candidate = Path.Combine(dir.FullName, "src", "XiaoPang.Desktop", "XiaoPang.Desktop.csproj");
            if (File.Exists(candidate))
            {
                csprojPath = candidate;
                break;
            }
            candidate = Path.Combine(dir.FullName, "desktop", "src", "XiaoPang.Desktop", "XiaoPang.Desktop.csproj");
            if (File.Exists(candidate))
            {
                csprojPath = candidate;
                break;
            }
            dir = dir.Parent;
        }

        Assert.NotNull(csprojPath);
        var doc = XDocument.Load(csprojPath!);
        var version = doc.Descendants("Version").Select(e => e.Value.Trim()).FirstOrDefault();
        Assert.Equal("0.5.3", version);
    }

    private static async Task<SavedAsset> SaveValidatedAudioAsync(
        string destDir,
        string safeStem,
        byte[] payload,
        string? contentType,
        string url)
    {
        var placeholderPath = Path.Combine(destDir, $"{safeStem}.audio");
        await using var ms = new MemoryStream(payload, writable: false);
        return await AssetTransfer.SaveAsync(
            ms,
            placeholderPath,
            payload.Length,
            CancellationToken.None,
            overwriteExisting: false,
            resolveFinalFileName: tempPath =>
                AudioMediaGuard.ResolveValidatedAudioFileName(tempPath, safeStem, contentType, url));
    }

    private static byte[] BuildTwoSyncedMp3Frames()
    {
        // MPEG-1 Layer III, 128 kbps, 44100 Hz, padding=0 => frame length = (144000 * 128) / 44100 = 417 bytes
        const int frameLen = 417;
        var buf = new byte[frameLen * 2];
        buf[0] = 0xFF;
        buf[1] = 0xFB;
        buf[2] = 0x90;
        buf[3] = 0x64;
        buf[frameLen] = 0xFF;
        buf[frameLen + 1] = 0xFB;
        buf[frameLen + 2] = 0x90;
        buf[frameLen + 3] = 0x64;
        return buf;
    }
}
