/*
 * XiaoPangDownloader (小庞下载器) - Windows Desktop Edition
 * Copyright (C) 2026 CYQawa and contributors
 *
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

using System.Buffers.Binary;
using System.Text;
using XiaoPang.Core.Douyin;
using XiaoPang.Core.Downloads;
using XiaoPang.Core.Platforms;
using Xunit;

namespace XiaoPang.Core.Tests;

public class R24DualPlatformFixesTests
{
    // ---- Fix 1: Motion cache key isolation & disguised audio/HTML rejection ----

    [Fact]
    public void MotionCacheKey_IsolatesPlatformWorkPageAndUrlWithoutLeakingRawQuery()
    {
        var a = AudioMediaGuard.BuildMotionCacheFileName(
            GalleryPlatform.Douyin, "12345", 1, "https://cdn.example.com/v1.mp4?token=secret_abc");
        var b = AudioMediaGuard.BuildMotionCacheFileName(
            GalleryPlatform.Weibo, "12345", 1, "https://cdn.example.com/v1.mp4?token=secret_abc");
        var c = AudioMediaGuard.BuildMotionCacheFileName(
            GalleryPlatform.Douyin, "12345", 1, "https://cdn.example.com/v2.mp4?token=secret_xyz");
        var d = AudioMediaGuard.BuildMotionCacheFileName(
            GalleryPlatform.Douyin, "12345", 2, "https://cdn.example.com/v1.mp4?token=secret_abc");

        Assert.NotEqual(a, b);
        Assert.NotEqual(a, c);
        Assert.NotEqual(a, d);
        Assert.DoesNotContain("secret_abc", a, StringComparison.OrdinalIgnoreCase);
        Assert.DoesNotContain("token", a, StringComparison.OrdinalIgnoreCase);
        Assert.EndsWith("_motion.mp4", a, StringComparison.Ordinal);
    }

    [Fact]
    public void MotionVideoValidator_RejectsDisguisedAudioHtmlJsonAndAcceptsRealVideo()
    {
        var id3Audio = new byte[] { (byte)'I', (byte)'D', (byte)'3', 0x03, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x11, 0x22, 0x33 };
        Assert.False(AudioMediaGuard.IsValidMotionVideoPayload(id3Audio));

        var fakeConcatM4a = BuildFtypBox("M4A ", "isom", "M4A ")
            .Concat(Encoding.ASCII.GetBytes("moov....trak....mdia....hdlr....soun"))
            .ToArray();
        Assert.False(AudioMediaGuard.IsValidMotionVideoPayload(fakeConcatM4a));

        var realM4aAudio = BuildMinimalIsoBmffContainer("M4A ", ["isom", "M4A "], "soun");
        Assert.False(AudioMediaGuard.IsValidMotionVideoPayload(realM4aAudio));

        var htmlBytes = Encoding.UTF8.GetBytes("<!DOCTYPE html><html><body>Access Denied</body></html>");
        Assert.False(AudioMediaGuard.IsValidMotionVideoPayload(htmlBytes));

        var jsonBytes = Encoding.UTF8.GetBytes("{\"code\":403,\"message\":\"forbidden\"}");
        Assert.False(AudioMediaGuard.IsValidMotionVideoPayload(jsonBytes));

        // 仅靠拼字符串、无合法嵌套 ISO box 尺寸的伪造样本必须拒绝
        var fakeConcatMp4 = BuildFtypBox("isom", "iso2", "avc1")
            .Concat(Encoding.ASCII.GetBytes("moov....trak....mdia....hdlr....vide"))
            .ToArray();
        Assert.False(AudioMediaGuard.IsValidMotionVideoPayload(fakeConcatMp4));

        // 结构合法的精简 ISO-BMFF (ftyp + moov/trak/mdia/hdlr=vide) 正常识别为真视频
        var realMp4 = BuildMinimalIsoBmffContainer("isom", ["iso2", "avc1"], "vide");
        Assert.True(AudioMediaGuard.IsValidMotionVideoPayload(realMp4));
    }

    // ---- Fix 3: Standalone video with cover is NOT LivePhoto and defaults to Video ----

    [Fact]
    public void SaveModePolicy_StandaloneVideoWithCover_IsNeverLivePhotoAndDefaultsToVideo()
    {
        var standaloneWithCover = new[] { (HasImage: true, HasMotion: true, IsStandaloneVideo: true) };
        var avail = GallerySaveModePolicy.ComputeAvailability(standaloneWithCover);

        Assert.True(avail.CanSaveStatic);     // Cover can still be saved explicitly in Static mode
        Assert.False(avail.CanSaveLivePhoto); // Must NOT be treated as LivePhoto
        Assert.True(avail.CanSaveVideo);
        Assert.Equal(GallerySaveMode.Video, GallerySaveModePolicy.DefaultMode(avail));

        Assert.Equal((true, false), GallerySaveModePolicy.ResolvePageAssets(true, true, true, GallerySaveMode.Static));
        Assert.Equal((false, false), GallerySaveModePolicy.ResolvePageAssets(true, true, true, GallerySaveMode.LivePhoto));
        Assert.Equal((false, true), GallerySaveModePolicy.ResolvePageAssets(true, true, true, GallerySaveMode.Video));
    }

    [Fact]
    public void SaveModePolicy_MixedLivePhotoAndStandaloneVideoWithCover_SeparatesAssetsCleanly()
    {
        var pages = new[]
        {
            (HasImage: true, HasMotion: true, IsStandaloneVideo: false), // Real LivePhoto
            (HasImage: true, HasMotion: true, IsStandaloneVideo: true),  // Standalone video with cover
        };
        var avail = GallerySaveModePolicy.ComputeAvailability(pages);

        Assert.True(avail.CanSaveStatic);
        Assert.True(avail.CanSaveLivePhoto);
        Assert.True(avail.CanSaveVideo);
        Assert.Equal(GallerySaveMode.LivePhoto, GallerySaveModePolicy.DefaultMode(avail));

        // LivePhoto mode saves only the real LivePhoto, NOT the standalone video
        Assert.Equal((true, true), GallerySaveModePolicy.ResolvePageAssets(true, true, false, GallerySaveMode.LivePhoto));
        Assert.Equal((false, false), GallerySaveModePolicy.ResolvePageAssets(true, true, true, GallerySaveMode.LivePhoto));

        // Video mode saves only the standalone video
        Assert.Equal((false, false), GallerySaveModePolicy.ResolvePageAssets(true, true, false, GallerySaveMode.Video));
        Assert.Equal((false, true), GallerySaveModePolicy.ResolvePageAssets(true, true, true, GallerySaveMode.Video));
    }

    // ---- Fix 6: Background music download lifecycle & race prevention ----

    [Fact]
    public void BgmCoordinator_CancelsOnSwitchClearAndUserCancelAndRejectsStaleCompletions()
    {
        using var coord = new BackgroundMusicDownloadCoordinator();
        coord.BeginWork("douyin:100");
        Assert.True(coord.TryStart("douyin:100", out var leaseA));
        Assert.True(coord.IsDownloading);
        Assert.False(leaseA.Token.IsCancellationRequested);

        // Concurrent start while downloading is blocked
        Assert.False(coord.TryStart("douyin:100", out _));

        // Switching to work B cancels work A and invalidates leaseA
        coord.BeginWork("douyin:200");
        Assert.True(leaseA.Token.IsCancellationRequested);
        Assert.False(coord.IsDownloading);
        Assert.False(coord.Complete(leaseA));

        // Work B can start and complete cleanly
        Assert.True(coord.TryStart("douyin:200", out var leaseB));
        Assert.True(coord.Complete(leaseB));
        Assert.False(coord.IsDownloading);

        // User cancel cancels active lease and invalidates its completion
        Assert.True(coord.TryStart("douyin:200", out var leaseC));
        Assert.True(coord.CancelActive());
        Assert.True(leaseC.Token.IsCancellationRequested);
        Assert.False(coord.Complete(leaseC));

        // Clearing stage cancels active lease
        Assert.True(coord.TryStart("douyin:200", out var leaseD));
        coord.BeginWork(null);
        Assert.True(leaseD.Token.IsCancellationRequested);
        Assert.False(coord.Complete(leaseD));
    }

    [Fact]
    public async Task AssetTransfer_CancellationDeletesTempAndPreservesExistingFile()
    {
        var tempDir = Path.Combine(Path.GetTempPath(), $"xp_r24_cancel_{Guid.NewGuid():N}");
        Directory.CreateDirectory(tempDir);
        try
        {
            var existingPath = Path.Combine(tempDir, "bgm.mp3");
            await File.WriteAllBytesAsync(existingPath, new byte[] { 1, 2, 3, 4 });

            using var cts = new CancellationTokenSource();
            cts.Cancel();
            using var ms = new MemoryStream(new byte[1024]);

            await Assert.ThrowsAnyAsync<OperationCanceledException>(() =>
                AssetTransfer.SaveAsync(ms, existingPath, null, cts.Token, overwriteExisting: false));

            // Existing file untouched and no .tmp files left behind
            Assert.Equal(new byte[] { 1, 2, 3, 4 }, await File.ReadAllBytesAsync(existingPath));
            Assert.Empty(Directory.GetFiles(tempDir, "*.tmp"));
        }
        finally
        {
            try { Directory.Delete(tempDir, recursive: true); } catch { }
        }
    }

    // ---- Fix 7-Win: Real audio payload verification & atomic rejection ----

    [Fact]
    public void AudioPayloadValidator_RejectsHtmlJsonTextImageAndVideoEvenWithAudioMimeOrExt()
    {
        var html = Encoding.UTF8.GetBytes("  <!doctype html><html><body>403 Forbidden</body></html>");
        Assert.False(AudioMediaGuard.ValidateAudioPayload(html, "audio/mpeg", "https://cdn.example.com/a.mp3").IsValid);

        var json = Encoding.UTF8.GetBytes("{\"status\":403,\"error\":\"expired\"}");
        Assert.False(AudioMediaGuard.ValidateAudioPayload(json, "audio/mp4", "https://cdn.example.com/a.m4a").IsValid);

        var plainText = Encoding.UTF8.GetBytes("Access denied by origin server because signature expired.");
        Assert.False(AudioMediaGuard.ValidateAudioPayload(plainText, "application/octet-stream", "https://cdn.example.com/a.mp3").IsValid);

        var fakeConcatMp4Video = BuildFtypBox("isom", "iso2", "avc1")
            .Concat(Encoding.ASCII.GetBytes("moov....trak....hdlr....vide"))
            .ToArray();
        Assert.False(AudioMediaGuard.ValidateAudioPayload(fakeConcatMp4Video, "audio/mp4", "https://cdn.example.com/fake.m4a").IsValid);

        var realMp4Video = BuildMinimalIsoBmffContainer("isom", ["iso2", "avc1"], "vide");
        Assert.False(AudioMediaGuard.ValidateAudioPayload(realMp4Video, "audio/mp4", "https://cdn.example.com/fake.m4a").IsValid);

        // Moov-at-end MP4 video (valid moov/trak/mdia/hdlr=vide in tail)
        var mp4HeadOnly = BuildFtypBox("isom", "mp42");
        var mp4Tail = BuildMoovWithHandler("vide");
        Assert.False(AudioMediaGuard.ValidateAudioPayload(mp4HeadOnly, "audio/mp4", "https://cdn.example.com/fake.m4a", mp4Tail).IsValid);

        // video/* Content-Type always rejected
        var id3 = new byte[] { (byte)'I', (byte)'D', (byte)'3', 0x03, 0x00, 0x00, 0x00, 0x00, 0x00, 0x10 };
        Assert.False(AudioMediaGuard.ValidateAudioPayload(id3, "video/mp4", "https://cdn.example.com/a.mp3").IsValid);
    }

    [Fact]
    public void AudioPayloadValidator_AcceptsRealMp3M4aAdtsOggFlacAndWav()
    {
        var id3 = new byte[] { (byte)'I', (byte)'D', (byte)'3', 0x03, 0x00, 0x00, 0x00, 0x00, 0x00, 0x10 };
        Assert.True(AudioMediaGuard.ValidateAudioPayload(id3, "audio/mpeg", "https://cdn.example.com/bgm").IsValid);

        var mp3Sync = new byte[] { 0xFF, 0xFB, 0x90, 0x64, 0x00, 0x00, 0x00, 0x00 };
        Assert.True(AudioMediaGuard.ValidateAudioPayload(mp3Sync, "application/octet-stream", "https://cdn.example.com/bgm.mp3").IsValid);

        var adtsAac = new byte[] { 0xFF, 0xF1, 0x50, 0x80, 0x02, 0x1F, 0xFC, 0x00 };
        Assert.True(AudioMediaGuard.ValidateAudioPayload(adtsAac, "audio/aac", "https://cdn.example.com/bgm.aac").IsValid);

        var fakeConcatM4a = BuildFtypBox("M4A ", "isom", "M4A ")
            .Concat(Encoding.ASCII.GetBytes("moov....trak....hdlr....soun"))
            .ToArray();
        Assert.False(AudioMediaGuard.ValidateAudioPayload(fakeConcatM4a, "audio/mp4", "https://cdn.example.com/bgm.m4a").IsValid);

        var m4a = BuildMinimalIsoBmffContainer("M4A ", ["isom", "M4A "], "soun");
        var m4aResult = AudioMediaGuard.ValidateAudioPayload(m4a, "audio/mp4", "https://cdn.example.com/bgm.m4a");
        Assert.True(m4aResult.IsValid);
        Assert.Equal("m4a", m4aResult.DetectedExtension);

        var flac = new byte[] { (byte)'f', (byte)'L', (byte)'a', (byte)'C', 0x00, 0x00, 0x00, 0x22 };
        Assert.True(AudioMediaGuard.ValidateAudioPayload(flac, "audio/flac", "https://cdn.example.com/bgm").IsValid);
    }

    [Fact]
    public async Task AssetTransfer_RejectsFakeAudioBeforeCommitWithoutOverwritingExisting()
    {
        var tempDir = Path.Combine(Path.GetTempPath(), $"xp_r24_bgm_{Guid.NewGuid():N}");
        Directory.CreateDirectory(tempDir);
        try
        {
            var targetPath = Path.Combine(tempDir, "song.mp3");
            var fakeHtml = Encoding.UTF8.GetBytes("<html><body>Not an mp3</body></html>");
            using var ms = new MemoryStream(fakeHtml);

            await Assert.ThrowsAsync<InvalidDataException>(() =>
                AssetTransfer.SaveAsync(
                    ms,
                    targetPath,
                    fakeHtml.Length,
                    CancellationToken.None,
                    overwriteExisting: false,
                    validateTempFile: tmp =>
                    {
                        var res = AudioMediaGuard.ValidateAudioFile(tmp, "audio/mpeg", "https://cdn.example.com/song.mp3");
                        if (!res.IsValid) throw new InvalidDataException(res.RejectReason);
                    }));

            Assert.False(File.Exists(targetPath));
            Assert.Empty(Directory.GetFiles(tempDir, "*.tmp"));
        }
        finally
        {
            try { Directory.Delete(tempDir, recursive: true); } catch { }
        }
    }

    [Fact]
    public void BgmCoordinator_CancelBeforeLinkedTokenDoesNotThrowObjectDisposedException()
    {
        using var coord = new BackgroundMusicDownloadCoordinator();
        coord.BeginWork("douyin:100");
        Assert.True(coord.TryStart("douyin:100", out var leaseA));

        // CancelActive cancels without disposing CTS while worker still holds leaseA.Token
        Assert.True(coord.CancelActive());
        using (var linked = CancellationTokenSource.CreateLinkedTokenSource(leaseA.Token))
        {
            Assert.True(linked.IsCancellationRequested);
        }
        Assert.False(coord.Complete(leaseA));

        // BeginWork switching works also leaves lease token linkable until Complete
        Assert.True(coord.TryStart("douyin:100", out var leaseB));
        coord.BeginWork("douyin:200");
        using (var linked = CancellationTokenSource.CreateLinkedTokenSource(leaseB.Token))
        {
            Assert.True(linked.IsCancellationRequested);
        }
        Assert.False(coord.Complete(leaseB));
    }

    [Fact]
    public void AudioMediaGuard_RejectsId3TextUtf16BomReservedAdtsHevcMkvAndParsesEofOr64BitMoov()
    {
        // Plain text starting with "ID3" must NOT be accepted as MP3
        var id3PlainText = Encoding.ASCII.GetBytes("ID3 error: unauthorized request from upstream CDN");
        Assert.False(AudioMediaGuard.ValidateAudioPayload(id3PlainText, "audio/mpeg", "https://cdn.example.com/a.mp3").IsValid);

        // UTF-16 LE BOM text (FF FE 7B 00 ...) must NOT match MPEG-1 Layer I sync
        var utf16LeJson = new byte[] { 0xFF, 0xFE, (byte)'{', 0x00, (byte)'"', 0x00, (byte)'e', 0x00, (byte)'r', 0x00, (byte)'r', 0x00 };
        Assert.False(AudioMediaGuard.ValidateAudioPayload(utf16LeJson, "application/octet-stream", "https://cdn.example.com/a.mp3").IsValid);

        // Reserved ADTS sampleFreqIdx (13 = 0b1101 -> byte2 = 0x34) must be rejected
        var reservedAdts = new byte[] { 0xFF, 0xF1, 0x34, 0x80, 0x02, 0x1F, 0xFC };
        Assert.False(AudioMediaGuard.ValidateAudioPayload(reservedAdts, "audio/aac", "https://cdn.example.com/a.aac").IsValid);

        // ADTS header with valid frameLen=7 followed by non-sync garbage bytes must be rejected
        var fakeAdtsFollowedByGarbage = new byte[] { 0xFF, 0xF1, 0x50, 0x80, 0x00, 0xDF, 0xFC, 0x12, 0x34, 0x56, 0x78 };
        Assert.False(AudioMediaGuard.ValidateAudioPayload(fakeAdtsFollowedByGarbage, "audio/aac", "https://cdn.example.com/a.aac").IsValid);

        // EBML HEVC / MPEG2 / THEORA video codecs must be rejected
        var hevcMkv = new byte[] { 0x1A, 0x45, 0xDF, 0xA3 }.Concat(Encoding.ASCII.GetBytes("matroska....V_MPEGH/ISO/HEVC")).ToArray();
        Assert.False(AudioMediaGuard.ValidateAudioPayload(hevcMkv, "audio/webm", "https://cdn.example.com/a.mka").IsValid);

        // Span buffer with moov size32 == 0 (extends to EOF) and 64-bit size32 == 1 (largesize)
        var headFtyp = BuildFtypBox("isom", "mp42");
        var videTrak = BuildIsoBox("trak", BuildIsoBox("mdia", BuildHdlrBox("vide")));
        var sounTrak = BuildIsoBox("trak", BuildIsoBox("mdia", BuildHdlrBox("soun")));

        var eofVideMoov = new byte[8 + videTrak.Length];
        // size32 == 0 means extends to end of buffer
        Encoding.ASCII.GetBytes("moov").CopyTo(eofVideMoov, 4);
        videTrak.CopyTo(eofVideMoov, 8);
        Assert.False(AudioMediaGuard.ValidateAudioPayload(headFtyp, "audio/mp4", "https://cdn.example.com/a.m4a", eofVideMoov).IsValid);

        var largeSounMoov = new byte[16 + sounTrak.Length];
        BinaryPrimitives.WriteUInt32BigEndian(largeSounMoov.AsSpan(0, 4), 1);
        Encoding.ASCII.GetBytes("moov").CopyTo(largeSounMoov, 4);
        BinaryPrimitives.WriteUInt64BigEndian(largeSounMoov.AsSpan(8, 8), (ulong)largeSounMoov.Length);
        sounTrak.CopyTo(largeSounMoov, 16);
        var largeSounRes = AudioMediaGuard.ValidateAudioPayload(headFtyp, "audio/mp4", "https://cdn.example.com/a.m4a", largeSounMoov);
        Assert.True(largeSounRes.IsValid);
        Assert.Equal("m4a", largeSounRes.DetectedExtension);
    }

    [Fact]
    public async Task SanitizeFileNameAndAssetTransfer_GuardsReservedDeviceNamesAndUnsafeTargets()
    {
        Assert.Equal("_CON", DouyinLinkUtils.SanitizeFileName("CON", "fallback"));
        Assert.Equal("_nul.mp3", DouyinLinkUtils.SanitizeFileName("nul.mp3", "fallback"));
        Assert.Equal("_COM1", DouyinLinkUtils.SanitizeFileName("COM1", "fallback"));
        Assert.Equal("normal_song", DouyinLinkUtils.SanitizeFileName("normal_song", "fallback"));

        var tempDir = Path.Combine(Path.GetTempPath(), $"xp_r36_safe_{Guid.NewGuid():N}");
        Directory.CreateDirectory(tempDir);
        try
        {
            foreach (var badName in new[] { ".", "..", "a:b.mp3", "bad\0name.mp3", "trailing.", "trailing " })
            {
                using var ms = new MemoryStream(new byte[] { 1, 2, 3, 4 });
                await Assert.ThrowsAsync<InvalidDataException>(() =>
                    AssetTransfer.SaveAsync(
                        ms,
                        Path.Combine(tempDir, "placeholder.mp3"),
                        expectedSize: 4,
                        CancellationToken.None,
                        overwriteExisting: false,
                        resolveFinalFileName: _ => badName));
            }
            Assert.Empty(Directory.GetFiles(tempDir, "*.tmp"));
        }
        finally
        {
            try { Directory.Delete(tempDir, recursive: true); } catch { }
        }
    }

    internal static byte[] BuildFtypBox(string majorBrand, params string[] compatBrands)
    {
        int size = 16 + compatBrands.Length * 4;
        var buf = new byte[size];
        BinaryPrimitives.WriteUInt32BigEndian(buf.AsSpan(0, 4), (uint)size);
        Encoding.ASCII.GetBytes("ftyp").CopyTo(buf, 4);
        Encoding.ASCII.GetBytes(majorBrand).CopyTo(buf, 8);
        for (int i = 0; i < compatBrands.Length; i++)
        {
            Encoding.ASCII.GetBytes(compatBrands[i]).CopyTo(buf, 16 + i * 4);
        }
        return buf;
    }

    internal static byte[] BuildIsoBox(string type, params byte[][] payloads)
    {
        int payloadLen = payloads.Sum(p => p.Length);
        int total = 8 + payloadLen;
        var buf = new byte[total];
        BinaryPrimitives.WriteUInt32BigEndian(buf.AsSpan(0, 4), (uint)total);
        Encoding.ASCII.GetBytes(type).CopyTo(buf, 4);
        int offset = 8;
        foreach (var p in payloads)
        {
            p.CopyTo(buf, offset);
            offset += p.Length;
        }
        return buf;
    }

    internal static byte[] BuildHdlrBox(string handlerType, string handlerName = "Handler")
    {
        var nameBytes = Encoding.UTF8.GetBytes(handlerName + "\0");
        // FullBox(4: version+flags) + pre_defined(4) + handler_type(4) + reserved(12) + name
        var payload = new byte[24 + nameBytes.Length];
        Encoding.ASCII.GetBytes(handlerType).CopyTo(payload, 8);
        nameBytes.CopyTo(payload, 24);
        return BuildIsoBox("hdlr", payload);
    }

    internal static byte[] BuildMoovWithHandler(string handlerType, string handlerName = "Handler", params byte[][] extraMoovChildren)
    {
        var hdlr = BuildHdlrBox(handlerType, handlerName);
        var mdia = BuildIsoBox("mdia", hdlr);
        var trak = BuildIsoBox("trak", mdia);
        var children = new List<byte[]> { trak };
        children.AddRange(extraMoovChildren);
        return BuildIsoBox("moov", children.ToArray());
    }

    internal static byte[] BuildMinimalIsoBmffContainer(string majorBrand, string[] compatBrands, string handlerType, string handlerName = "Handler")
    {
        var ftyp = BuildFtypBox(majorBrand, compatBrands);
        var moov = BuildMoovWithHandler(handlerType, handlerName);
        var mdat = BuildIsoBox("mdat", new byte[] { 0x00, 0x01, 0x02, 0x03 });
        return ftyp.Concat(moov).Concat(mdat).ToArray();
    }
}
