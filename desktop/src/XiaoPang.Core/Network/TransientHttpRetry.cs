using System.Net.Http;

namespace XiaoPang.Core.Network;

/// <summary>
/// Retries idempotent HTTP GET requests once on transient transport/TLS handshake failures
/// (HttpRequestException with no HTTP status code), never retrying 4xx/5xx or cancellations.
/// </summary>
public static class TransientHttpRetry
{
    public static bool IsTransientTransportError(Exception ex) =>
        ex is HttpRequestException hre && hre.StatusCode is null;

    public static async Task<T> ExecuteIdempotentAsync<T>(
        Func<CancellationToken, Task<T>> action,
        CancellationToken ct = default,
        int maxRetries = 1,
        int delayMs = 350)
    {
        for (int attempt = 0; ; attempt++)
        {
            ct.ThrowIfCancellationRequested();
            try
            {
                return await action(ct);
            }
            catch (OperationCanceledException)
            {
                throw;
            }
            catch (Exception ex) when (attempt < maxRetries && IsTransientTransportError(ex))
            {
                if (delayMs > 0)
                {
                    await Task.Delay(delayMs, ct);
                }
            }
        }
    }
}
