using System.ComponentModel;
using System.Diagnostics;
using System.Globalization;

namespace PolyDock.Server.Transport;

public sealed record ProcessResult(int ExitCode, string Output, string Error);

public interface IProcessRunner
{
    /// <param name="captureOutput">False leaves the output streams alone.</param>
    Task<ProcessResult> RunAsync(
        string fileName, IReadOnlyList<string> arguments, bool captureOutput, CancellationToken cancellationToken);
}

/// <summary>Runs a program directly, never through a shell, and gives up after 15 seconds.</summary>
public sealed class ProcessRunner : IProcessRunner
{
    public async Task<ProcessResult> RunAsync(
        string fileName, IReadOnlyList<string> arguments, bool captureOutput, CancellationToken cancellationToken)
    {
        var start = new ProcessStartInfo(fileName)
        {
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardOutput = captureOutput,
            RedirectStandardError = captureOutput,
        };
        foreach (var argument in arguments) start.ArgumentList.Add(argument);

        using var limit = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        limit.CancelAfter(TimeSpan.FromSeconds(15));
        using var process = Process.Start(start) ?? throw new InvalidOperationException("Process did not start.");
        try
        {
            var output = captureOutput ? process.StandardOutput.ReadToEndAsync(limit.Token) : Task.FromResult("");
            var error = captureOutput ? process.StandardError.ReadToEndAsync(limit.Token) : Task.FromResult("");
            await process.WaitForExitAsync(limit.Token);
            return new ProcessResult(process.ExitCode, await output, await error);
        }
        catch (OperationCanceledException)
        {
            try
            {
                process.Kill();
            }
            catch (InvalidOperationException)
            {
            }

            cancellationToken.ThrowIfCancellationRequested();
            throw new TimeoutException("adb did not answer.");
        }
    }
}

public sealed record AdbDevice(string Serial, string State, string? Model);

public enum UsbState
{
    Disabled,
    AdbNotFound,
    NoDevice,
    NotAuthorized,
    Ready,
    Failed,
}

public sealed record UsbStatus(UsbState State, string Message);

/// <summary>Keeps `adb reverse tcp:47810` in place on every connected, authorised phone.</summary>
public sealed class AdbReverse(Func<string?> findAdb, IProcessRunner runner, int hostPort)
{
    /// <summary>The port the phone connects to on its own loopback.</summary>
    public const int DevicePort = ServerSettings.DefaultTcpPort;

    private readonly SemaphoreSlim _gate = new(1, 1);
    private readonly HashSet<string> _forwarded = [];
    private string? _startedAdb;

    private static string Remote => string.Create(CultureInfo.InvariantCulture, $"tcp:{DevicePort}");

    public async Task<UsbStatus> RefreshAsync(CancellationToken cancellationToken = default)
    {
        await _gate.WaitAsync(cancellationToken);
        try
        {
            return await RefreshCoreAsync(cancellationToken);
        }
        catch (Exception exception) when (exception is Win32Exception or IOException
            or InvalidOperationException or TimeoutException)
        {
            return new UsbStatus(UsbState.Failed, $"adb failed: {exception.Message}");
        }
        finally
        {
            _gate.Release();
        }
    }

    private async Task<UsbStatus> RefreshCoreAsync(CancellationToken cancellationToken)
    {
        var adb = findAdb();
        if (adb is null)
        {
            return new UsbStatus(UsbState.AdbNotFound, "adb.exe was not found. Install Android SDK Platform-Tools.");
        }

        if (_startedAdb != adb)
        {
            // The adb daemon inherits the pipes of whichever command starts it and keeps
            // them open, so start it without any before reading output.
            await runner.RunAsync(adb, ["start-server"], captureOutput: false, cancellationToken);
            _startedAdb = adb;
        }

        var listing = await runner.RunAsync(adb, ["devices", "-l"], captureOutput: true, cancellationToken);
        if (listing.ExitCode != 0)
        {
            _startedAdb = null;
            return new UsbStatus(UsbState.Failed, "adb could not list devices.");
        }

        var devices = ParseDevices(listing.Output);
        _forwarded.Clear();
        var names = new List<string>();
        var failures = 0;
        foreach (var device in devices.Where(d => d.State == "device"))
        {
            var result = await runner.RunAsync(
                adb,
                ["-s", device.Serial, "reverse", Remote, string.Create(CultureInfo.InvariantCulture, $"tcp:{hostPort}")],
                captureOutput: true,
                cancellationToken);
            if (result.ExitCode != 0)
            {
                failures++;
                continue;
            }

            _forwarded.Add(device.Serial);
            names.Add(device.Model ?? device.Serial);
        }

        if (names.Count > 0) return new UsbStatus(UsbState.Ready, $"USB ready: {string.Join(", ", names)}");
        if (failures > 0) return new UsbStatus(UsbState.Failed, "adb reverse failed. Reconnect the cable.");
        if (devices.Any(d => d.State == "unauthorized"))
        {
            return new UsbStatus(UsbState.NotAuthorized, "Unlock your phone and allow USB debugging for this PC.");
        }

        return new UsbStatus(UsbState.NoDevice, "No phone found. Connect it by USB with USB debugging on.");
    }

    /// <summary>Removes the forwarding this instance set up.</summary>
    public async Task RemoveAsync(CancellationToken cancellationToken = default)
    {
        await _gate.WaitAsync(cancellationToken);
        try
        {
            if (findAdb() is not { } adb) return;
            foreach (var serial in _forwarded)
            {
                await runner.RunAsync(
                    adb, ["-s", serial, "reverse", "--remove", Remote], captureOutput: true, cancellationToken);
            }

            _forwarded.Clear();
        }
        catch (Exception exception) when (exception is Win32Exception or IOException
            or InvalidOperationException or TimeoutException)
        {
            // Unplugged phones lose the mapping by themselves.
        }
        finally
        {
            _gate.Release();
        }
    }

    /// <summary>Parses the output of `adb devices -l`.</summary>
    public static IReadOnlyList<AdbDevice> ParseDevices(string output)
    {
        var devices = new List<AdbDevice>();
        var inList = false;
        foreach (var line in output.Split('\n', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries))
        {
            if (line.StartsWith("List of devices", StringComparison.Ordinal))
            {
                inList = true;
                continue;
            }

            if (!inList || line.StartsWith('*')) continue;
            var parts = line.Split([' ', '\t'], StringSplitOptions.RemoveEmptyEntries);
            if (parts.Length < 2) continue;
            var model = parts.FirstOrDefault(p => p.StartsWith("model:", StringComparison.Ordinal));
            devices.Add(new AdbDevice(parts[0], parts[1], model?["model:".Length..].Replace('_', ' ')));
        }

        return devices;
    }

    /// <summary>Looks in the Android SDK locations, then on PATH.</summary>
    public static string? FindAdb()
    {
        var executable = OperatingSystem.IsWindows() ? "adb.exe" : "adb";
        var candidates = new List<string>();
        foreach (var variable in (string[])["ANDROID_HOME", "ANDROID_SDK_ROOT"])
        {
            if (Environment.GetEnvironmentVariable(variable) is { Length: > 0 } root)
            {
                candidates.Add(Path.Combine(root, "platform-tools", executable));
            }
        }

        var local = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
        if (local.Length > 0) candidates.Add(Path.Combine(local, "Android", "Sdk", "platform-tools", executable));

        // Only full paths, so a stray adb.exe in the working folder is never picked up.
        candidates.AddRange((Environment.GetEnvironmentVariable("PATH") ?? "")
            .Split(Path.PathSeparator, StringSplitOptions.RemoveEmptyEntries)
            .Where(Path.IsPathFullyQualified)
            .Select(folder => Path.Combine(folder, executable)));

        return candidates.FirstOrDefault(File.Exists);
    }
}
