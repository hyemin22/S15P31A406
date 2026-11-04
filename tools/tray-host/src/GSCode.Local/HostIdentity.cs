using System.Diagnostics;
using System.Security.AccessControl;
using System.Security.Principal;

namespace GSCode.Local;

public sealed record HostIdentity(string PipeName, string MutexName, string StateDirectory)
{
    public static HostIdentity Current(Guid? testScope = null, string? testRoot = null)
    {
        var sid = WindowsIdentity.GetCurrent().User?.Value ?? throw new InvalidOperationException("Windows user required");
        var session = Process.GetCurrentProcess().SessionId;
        var suffix = testScope.HasValue ? $".test.{testScope:N}" : "";
        var name = $"GSCode.Tray.{sid}.{session}{suffix}";
        var root = testScope.HasValue
            ? Path.Combine(Path.GetFullPath(testRoot ?? throw new ArgumentException("Test root required")), testScope.Value.ToString("N"))
            : Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "GSCode", "Tray", $"session-{session}");
        return new HostIdentity(name, name, root);
    }

    public Mutex CreateMutex() => new(false, MutexName,
        new NamedWaitHandleOptions { CurrentUserOnly = true, CurrentSessionOnly = true });

    public static void SecureDirectory(string path)
    {
        var directory = Directory.CreateDirectory(path);
        if (directory.Attributes.HasFlag(FileAttributes.ReparsePoint)) throw new IOException("State directory cannot be a link");
        var user = WindowsIdentity.GetCurrent().User ?? throw new InvalidOperationException("Windows user required");
        var security = new DirectorySecurity();
        security.SetOwner(user);
        security.SetAccessRuleProtection(true, false);
        security.AddAccessRule(new FileSystemAccessRule(user, FileSystemRights.FullControl,
            InheritanceFlags.ContainerInherit | InheritanceFlags.ObjectInherit, PropagationFlags.None, AccessControlType.Allow));
        directory.SetAccessControl(security);
    }
}
