using System.Text;

namespace XiaoPang.Core.Integration;

/// <summary>
/// Zero-dependency ISO/IEC 18004 QR Code encoder (Byte mode, ECC Level L, Versions 1..5, up to 106 UTF-8 bytes).
/// Designed for offline local-LAN URL QR rendering without external libraries or web APIs.
/// </summary>
public static class MiniQrCodeGenerator
{
    private sealed record VersionSpec(int Version, int Size, int DataCodewords, int EcCodewords, int AlignmentPos);

    // ISO/IEC 18004 Table 9 (ECC Level L, Versions 1..5 are all single RS block).
    private static readonly VersionSpec[] Specs =
    [
        new(1, 21, 19, 7, 0),
        new(2, 25, 34, 10, 18),
        new(3, 29, 55, 15, 22),
        new(4, 33, 80, 20, 26),
        new(5, 37, 108, 26, 30)
    ];

    public const int MaxUtf8Bytes = 106;

    /// <summary>
    /// Encodes <paramref name="text"/> into a square boolean matrix (true = dark module, false = light module)
    /// without quiet zone. Callers should render a 4-module white quiet zone around the matrix.
    /// </summary>
    public static bool[,] Encode(string text)
    {
        if (string.IsNullOrEmpty(text))
        {
            throw new ArgumentException("QR text cannot be empty.", nameof(text));
        }

        var payload = Encoding.UTF8.GetBytes(text);
        var spec = Specs.FirstOrDefault(s => payload.Length <= s.DataCodewords - 2)
            ?? throw new ArgumentOutOfRangeException(nameof(text), $"QR payload exceeds {MaxUtf8Bytes} UTF-8 bytes.");

        var dataCodewords = BuildDataCodewords(payload, spec.DataCodewords);
        var ecCodewords = ComputeReedSolomon(dataCodewords, spec.EcCodewords);
        var allCodewords = new byte[dataCodewords.Length + ecCodewords.Length];
        Buffer.BlockCopy(dataCodewords, 0, allCodewords, 0, dataCodewords.Length);
        Buffer.BlockCopy(ecCodewords, 0, allCodewords, dataCodewords.Length, ecCodewords.Length);

        var size = spec.Size;
        var baseModules = new bool[size, size];
        var isFunction = new bool[size, size];

        DrawFunctionPatterns(baseModules, isFunction, spec);
        PlaceDataBits(baseModules, isFunction, allCodewords);

        // Evaluate all 8 ISO masks and pick the lowest penalty score.
        int bestMask = 0;
        int bestPenalty = int.MaxValue;
        bool[,]? bestGrid = null;

        for (int mask = 0; mask < 8; mask++)
        {
            var candidate = (bool[,])baseModules.Clone();
            ApplyMask(candidate, isFunction, mask);
            WriteFormatBits(candidate, mask);
            int penalty = ComputePenalty(candidate);
            if (penalty < bestPenalty)
            {
                bestPenalty = penalty;
                bestMask = mask;
                bestGrid = candidate;
            }
        }

        _ = bestMask;
        return bestGrid!;
    }

    private static byte[] BuildDataCodewords(byte[] payload, int capacityBytes)
    {
        var bits = new List<bool>(capacityBytes * 8);
        AppendBits(bits, 0b0100, 4); // Byte mode indicator
        AppendBits(bits, payload.Length, 8); // 8-bit char count (Versions 1..9)
        foreach (var b in payload)
        {
            AppendBits(bits, b, 8);
        }

        int totalBits = capacityBytes * 8;
        int termLen = Math.Min(4, totalBits - bits.Count);
        AppendBits(bits, 0, termLen);

        while (bits.Count % 8 != 0)
        {
            bits.Add(false);
        }

        var result = new byte[capacityBytes];
        int byteCount = bits.Count / 8;
        for (int i = 0; i < byteCount; i++)
        {
            byte val = 0;
            for (int bit = 0; bit < 8; bit++)
            {
                val = (byte)((val << 1) | (bits[i * 8 + bit] ? 1 : 0));
            }
            result[i] = val;
        }

        byte[] padBytes = [0xEC, 0x11];
        for (int i = byteCount; i < capacityBytes; i++)
        {
            result[i] = padBytes[(i - byteCount) & 1];
        }

        return result;
    }

    private static void AppendBits(List<bool> bits, int value, int count)
    {
        for (int i = count - 1; i >= 0; i--)
        {
            bits.Add(((value >> i) & 1) != 0);
        }
    }

    private static byte[] ComputeReedSolomon(byte[] data, int ecCount)
    {
        var gen = BuildGeneratorPolynomial(ecCount);
        var rem = new byte[ecCount];
        foreach (var b in data)
        {
            byte factor = (byte)(b ^ rem[0]);
            Array.Copy(rem, 1, rem, 0, ecCount - 1);
            rem[ecCount - 1] = 0;
            if (factor != 0)
            {
                for (int i = 0; i < ecCount; i++)
                {
                    rem[i] ^= GfMultiply(gen[i], factor);
                }
            }
        }
        return rem;
    }

    private static byte[] BuildGeneratorPolynomial(int degree)
    {
        // Generator polynomial coefficients excluding leading x^degree term (= 1).
        var poly = new byte[degree];
        poly[degree - 1] = 1;
        byte root = 1;
        for (int i = 0; i < degree; i++)
        {
            for (int j = 0; j < degree; j++)
            {
                poly[j] = GfMultiply(poly[j], root);
                if (j + 1 < degree)
                {
                    poly[j] ^= poly[j + 1];
                }
            }
            root = GfMultiply(root, 0x02);
        }
        return poly;
    }

    private static byte GfMultiply(byte a, byte b)
    {
        int x = a;
        int y = b;
        int result = 0;
        for (int i = 0; i < 8; i++)
        {
            if ((y & 1) != 0) result ^= x;
            bool hi = (x & 0x80) != 0;
            x = (x << 1) & 0xFF;
            if (hi) x ^= 0x1D; // primitive polynomial x^8 + x^4 + x^3 + x^2 + 1 (0x11D)
            y >>= 1;
        }
        return (byte)result;
    }

    private static void DrawFunctionPatterns(bool[,] grid, bool[,] isFn, VersionSpec spec)
    {
        int n = spec.Size;

        void SetFn(int r, int c, bool dark)
        {
            if (r < 0 || c < 0 || r >= n || c >= n) return;
            grid[r, c] = dark;
            isFn[r, c] = true;
        }

        void DrawFinder(int topRow, int leftCol)
        {
            for (int dr = -1; dr <= 7; dr++)
            {
                for (int dc = -1; dc <= 7; dc++)
                {
                    bool inFinder = dr is >= 0 and <= 6 && dc is >= 0 and <= 6;
                    bool dark = inFinder && (
                        dr == 0 || dr == 6 || dc == 0 || dc == 6 ||
                        (dr is >= 2 and <= 4 && dc is >= 2 and <= 4));
                    SetFn(topRow + dr, leftCol + dc, dark);
                }
            }
        }

        DrawFinder(0, 0);
        DrawFinder(0, n - 7);
        DrawFinder(n - 7, 0);

        // Timing patterns
        for (int i = 8; i < n - 8; i++)
        {
            bool dark = (i & 1) == 0;
            SetFn(6, i, dark);
            SetFn(i, 6, dark);
        }

        // Alignment pattern (Versions 2..5 have a single alignment center at (pos, pos))
        if (spec.AlignmentPos > 0)
        {
            int center = spec.AlignmentPos;
            for (int dr = -2; dr <= 2; dr++)
            {
                for (int dc = -2; dc <= 2; dc++)
                {
                    int dist = Math.Max(Math.Abs(dr), Math.Abs(dc));
                    SetFn(center + dr, center + dc, dist != 1);
                }
            }
        }

        // Reserve format info strips (actual bits written after masking)
        for (int i = 0; i <= 8; i++)
        {
            if (i != 6)
            {
                SetFn(8, i, false);
                SetFn(i, 8, false);
            }
        }
        for (int i = n - 8; i < n; i++)
        {
            SetFn(8, i, false);
        }
        for (int i = n - 7; i < n; i++)
        {
            SetFn(i, 8, false);
        }

        // Fixed dark module
        SetFn(4 * spec.Version + 9, 8, true);
    }

    private static void PlaceDataBits(bool[,] grid, bool[,] isFn, byte[] codewords)
    {
        int n = grid.GetLength(0);
        int bitIdx = 0;
        int totalBits = codewords.Length * 8;

        for (int right = n - 1; right >= 1; right -= 2)
        {
            if (right == 6) right = 5; // skip vertical timing column
            bool upward = (((n - 1 - right) / 2) & 1) == 0;
            for (int vert = 0; vert < n; vert++)
            {
                int r = upward ? n - 1 - vert : vert;
                for (int j = 0; j < 2; j++)
                {
                    int c = right - j;
                    if (isFn[r, c]) continue;
                    bool dark = false;
                    if (bitIdx < totalBits)
                    {
                        dark = ((codewords[bitIdx >> 3] >> (7 - (bitIdx & 7))) & 1) != 0;
                        bitIdx++;
                    }
                    grid[r, c] = dark;
                }
            }
        }
    }

    private static void ApplyMask(bool[,] grid, bool[,] isFn, int mask)
    {
        int n = grid.GetLength(0);
        for (int r = 0; r < n; r++)
        {
            for (int c = 0; c < n; c++)
            {
                if (isFn[r, c]) continue;
                bool invert = mask switch
                {
                    0 => ((r + c) & 1) == 0,
                    1 => (r & 1) == 0,
                    2 => c % 3 == 0,
                    3 => (r + c) % 3 == 0,
                    4 => (((r / 2) + (c / 3)) & 1) == 0,
                    5 => ((r * c) & 1) + (r * c) % 3 == 0,
                    6 => ((((r * c) & 1) + (r * c) % 3) & 1) == 0,
                    7 => ((((r + c) & 1) + (r * c) % 3) & 1) == 0,
                    _ => false
                };
                if (invert) grid[r, c] = !grid[r, c];
            }
        }
    }

    private static void WriteFormatBits(bool[,] grid, int mask)
    {
        // ECC Level L format indicator = 01 (2 bits) + 3-bit mask -> 5-bit data
        int data = (0b01 << 3) | (mask & 7);
        int rem = data;
        for (int i = 0; i < 10; i++)
        {
            rem = (rem << 1) ^ (((rem >> 9) & 1) * 0x537);
        }
        int bits = ((data << 10) | rem) ^ 0x5412;

        int n = grid.GetLength(0);

        // Copy 1: around top-left finder
        for (int i = 0; i <= 5; i++) grid[i, 8] = ((bits >> i) & 1) != 0;
        grid[7, 8] = ((bits >> 6) & 1) != 0;
        grid[8, 8] = ((bits >> 7) & 1) != 0;
        grid[8, 7] = ((bits >> 8) & 1) != 0;
        for (int i = 9; i < 15; i++) grid[8, 14 - i] = ((bits >> i) & 1) != 0;

        // Copy 2: top-right & bottom-left
        for (int i = 0; i < 8; i++) grid[8, n - 1 - i] = ((bits >> i) & 1) != 0;
        for (int i = 8; i < 15; i++) grid[n - 15 + i, 8] = ((bits >> i) & 1) != 0;
    }

    private static int ComputePenalty(bool[,] grid)
    {
        int n = grid.GetLength(0);
        int penalty = 0;

        // Rule 1: adjacent modules in row/col with same color
        for (int r = 0; r < n; r++)
        {
            int runLen = 1;
            for (int c = 1; c < n; c++)
            {
                if (grid[r, c] == grid[r, c - 1])
                {
                    runLen++;
                    if (runLen == 5) penalty += 3;
                    else if (runLen > 5) penalty += 1;
                }
                else runLen = 1;
            }
        }
        for (int c = 0; c < n; c++)
        {
            int runLen = 1;
            for (int r = 1; r < n; r++)
            {
                if (grid[r, c] == grid[r - 1, c])
                {
                    runLen++;
                    if (runLen == 5) penalty += 3;
                    else if (runLen > 5) penalty += 1;
                }
                else runLen = 1;
            }
        }

        // Rule 2: 2x2 blocks of same color
        for (int r = 0; r < n - 1; r++)
        {
            for (int c = 0; c < n - 1; c++)
            {
                bool v = grid[r, c];
                if (v == grid[r, c + 1] && v == grid[r + 1, c] && v == grid[r + 1, c + 1])
                {
                    penalty += 3;
                }
            }
        }

        // Rule 4: dark/light balance
        int dark = 0;
        for (int r = 0; r < n; r++)
            for (int c = 0; c < n; c++)
                if (grid[r, c]) dark++;
        int k = Math.Abs(dark * 20 - n * n * 10) / (n * n);
        penalty += k * 10;

        return penalty;
    }
}
