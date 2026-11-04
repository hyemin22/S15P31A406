using System.Diagnostics;
using GSCode.Local;
using Microsoft.Win32;

namespace GSCode.Tray;

internal sealed class TrayContext : ApplicationContext
{
    private readonly OperationEngine engine;
    private readonly Control dispatcher = new();
    private readonly NotifyIcon icon;
    private readonly Icon image;
    private readonly ContextMenuStrip menu = new();
    private readonly System.Windows.Forms.Timer timer = new() { Interval = 1000 };
    private readonly ToolStripMenuItem status = new("GSCode · 준비됨") { Enabled = false };
    private readonly ToolStripMenuItem active = new("실행 작업 0개") { Enabled = false };
    private int exiting;

    public TrayContext(OperationEngine engine, HostIdentity identity)
    {
        this.engine = engine;
        _ = dispatcher.Handle;
        using var resource = typeof(TrayContext).Assembly.GetManifestResourceStream("GSCode.Tray.ico")!;
        image = new Icon(resource);
        menu.Items.AddRange([status, active, new ToolStripSeparator()]);
        menu.Items.Add("상태 폴더 열기", null, (_, _) => Process.Start(new ProcessStartInfo(identity.StateDirectory) { UseShellExecute = true }));
        menu.Items.Add("종료", null, async (_, _) =>
        {
            var reply = await engine.HandleAsync(new Request(1, Guid.NewGuid(), "host.status"));
            if (reply.ActiveCount > 0 && MessageBox.Show(
                $"실행 중인 작업 {reply.ActiveCount}개를 종료하고 GSCode를 닫을까요?",
                "GSCode 종료", MessageBoxButtons.YesNo, MessageBoxIcon.Question) != DialogResult.Yes) return;
            RequestExit();
        });
        icon = new NotifyIcon { Icon = image, Text = "GSCode · 준비됨", ContextMenuStrip = menu, Visible = true };
        timer.Tick += async (_, _) =>
        {
            if (exiting != 0) return;
            var reply = await engine.HandleAsync(new Request(1, Guid.NewGuid(), "host.status"));
            if (exiting != 0) return;
            active.Text = $"실행 작업 {reply.ActiveCount}개";
            status.Text = reply.HostState == "ready" ? "GSCode · 준비됨" : "GSCode · 종료 중";
            icon.Text = $"GSCode · 실행 작업 {reply.ActiveCount}개";
        };
        timer.Start();
        SystemEvents.SessionEnding += OnSessionEnding;
    }

    private void OnSessionEnding(object sender, SessionEndingEventArgs args) => RequestExit();

    public void RequestExit()
    {
        if (Interlocked.Exchange(ref exiting, 1) != 0) return;
        dispatcher.BeginInvoke(async () =>
        {
            timer.Stop();
            status.Text = "GSCode · 종료 중";
            try { await engine.DrainAsync(); }
            finally { icon.Visible = false; ExitThread(); }
        });
    }

    protected override void Dispose(bool disposing)
    {
        if (disposing)
        {
            SystemEvents.SessionEnding -= OnSessionEnding;
            timer.Dispose();
            icon.Visible = false;
            icon.Dispose();
            image.Dispose();
            menu.Dispose();
            dispatcher.Dispose();
        }
        base.Dispose(disposing);
    }
}
