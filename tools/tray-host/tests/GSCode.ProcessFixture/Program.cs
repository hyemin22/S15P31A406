using System.Diagnostics;
using System.Text.Json;

var mode = args[0];
var directory = args[1];
Directory.CreateDirectory(directory);
if (mode == "args")
{
    File.WriteAllText(Path.Combine(directory, "args.json"), JsonSerializer.Serialize(args.Skip(2).ToArray()));
    return 0;
}
File.AppendAllText(Path.Combine(directory, "starts.txt"), $"{Environment.ProcessId}\n");
if (mode == "spawn")
{
    var info = new ProcessStartInfo(Environment.ProcessPath!) { UseShellExecute = false, CreateNoWindow = true };
    info.ArgumentList.Add("ignore");
    info.ArgumentList.Add(Path.Combine(directory, "child"));
    using var child = Process.Start(info)!;
    File.WriteAllText(Path.Combine(directory, "child.pid"), child.Id.ToString());
}
File.WriteAllText(Path.Combine(directory, "ready"), Environment.ProcessId.ToString());
if (mode == "quick") return 0;
if (mode == "ignore") await Task.Delay(Timeout.Infinite);
while (Console.ReadLine() is { } line)
    if (line == "stop") break;
File.WriteAllText(Path.Combine(directory, "closed"), "ok");
return 0;
