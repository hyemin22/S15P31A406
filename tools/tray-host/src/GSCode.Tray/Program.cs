using GSCode.Local;

namespace GSCode.Tray;

internal static class Program
{
    [STAThread]
    private static int Main(string[] args)
    {
        LaunchOptions? options = null;
        try
        {
            options = LaunchOptions.Parse(args);
            using var mutex = options.Identity.CreateMutex();
            var acquired = false;
            try
            {
                for (var attempt = 0; attempt < 3; attempt++)
                {
                    try { acquired = mutex.WaitOne(0); }
                    catch (AbandonedMutexException) { acquired = true; }
                    if (acquired) break;
                    try
                    {
                        var reply = PipeClient.SendAsync(options.Identity, options.Request, 1).GetAwaiter().GetResult();
                        return reply.Success ? 0 : 2;
                    }
                    catch (RequestException error) when (error.Code == "host_unavailable") { }
                }
                if (!acquired) throw new RequestException("host_unavailable");
                return RunOwner(options);
            }
            finally
            {
                // Windows Mutex는 획득한 STA 스레드에서만 해제한다.
                if (acquired) mutex.ReleaseMutex();
            }
        }
        catch (Exception error)
        {
            var code = error is RequestException requestError ? requestError.Code : "host_start_failed";
            if (options is not null)
            {
                try
                {
                    HostIdentity.SecureDirectory(options.Identity.StateDirectory);
                    File.WriteAllText(Path.Combine(options.Identity.StateDirectory, "last-error.txt"), code);
                }
                catch (IOException) { }
                catch (UnauthorizedAccessException) { }
            }
            if (options?.Headless != true)
                MessageBox.Show($"GSCode를 시작하지 못했습니다. ({code})", "GSCode", MessageBoxButtons.OK, MessageBoxIcon.Error);
            return 2;
        }
    }

    private static int RunOwner(LaunchOptions options)
    {
        var engine = new OperationEngine(options.Identity.StateDirectory);
        try
        {
            if (options.Headless)
            {
                using var stop = new ManualResetEventSlim();
                engine.FatalError += stop.Set;
                var server = new PipeServer(options.Identity, engine, stop.Set);
                try
                {
                    server.Start();
                    var first = engine.HandleAsync(options.Request).GetAwaiter().GetResult();
                    if (!first.Success) return 2;
                    if (options.Request.Action != "host.shutdown") stop.Wait();
                    engine.DrainAsync().GetAwaiter().GetResult();
                }
                finally { server.DisposeAsync().AsTask().GetAwaiter().GetResult(); }
            }
            else
            {
                ApplicationConfiguration.Initialize();
                using var tray = new TrayContext(engine, options.Identity);
                var server = new PipeServer(options.Identity, engine, tray.RequestExit);
                try
                {
                    engine.FatalError += tray.RequestExit;
                    server.Start();
                    var first = engine.HandleAsync(options.Request).GetAwaiter().GetResult();
                    if (!first.Success) return 2;
                    if (options.Request.Action != "host.shutdown") Application.Run(tray);
                    engine.DrainAsync().GetAwaiter().GetResult();
                }
                finally { server.DisposeAsync().AsTask().GetAwaiter().GetResult(); }
            }
            return 0;
        }
        finally { engine.DisposeAsync().AsTask().GetAwaiter().GetResult(); }
    }
}
