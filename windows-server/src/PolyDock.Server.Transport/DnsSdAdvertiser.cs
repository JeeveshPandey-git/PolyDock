using System.Net;
using System.Runtime.InteropServices;
using System.Runtime.Versioning;
using System.Text;

namespace PolyDock.Server.Transport;

/// <summary>
/// Advertises `_polydock._tcp` with the DNS-SD API built into Windows (PROTOCOL.md
/// section 2). Discovery is only a hint: trust comes from the pinned certificate.
/// </summary>
[SupportedOSPlatform("windows")]
public sealed class DnsSdAdvertiser : IAsyncDisposable
{
    public const string ServiceType = "_polydock._tcp";

    private const uint QueryRequestVersion1 = 1;
    private const uint RequestPending = 9506;
    private static readonly TimeSpan CallbackWait = TimeSpan.FromSeconds(3);

    // Held in a field so the garbage collector cannot free it while Windows may call it.
    private readonly RegisterComplete _callback;
    private IntPtr _instance;
    private IntPtr _request;
    private TaskCompletionSource<uint>? _completion;
    private bool _registered;

    public DnsSdAdvertiser() => _callback = OnComplete;

    /// <summary>A DNS label: no dots and at most 63 bytes of UTF-8.</summary>
    public static string InstanceName(string machineName)
    {
        var name = machineName.Replace('.', '-').Replace('\\', '-').Trim();
        while (Encoding.UTF8.GetByteCount(name) > 63) name = name[..^1];
        return name.Length == 0 ? "PolyDock" : name;
    }

    /// <summary>Returns false if Windows refused the registration.</summary>
    public async Task<bool> RegisterAsync(string serverId, byte protocolVersion, string versionName, int port)
    {
        if (_instance != IntPtr.Zero) throw new InvalidOperationException("Already registered.");

        string[] keys = ["id", "pv", "ver"];
        string[] values = [serverId, protocolVersion.ToString(System.Globalization.CultureInfo.InvariantCulture), versionName];
        _instance = DnsServiceConstructInstance(
            $"{InstanceName(Environment.MachineName)}.{ServiceType}.local",
            $"{Dns.GetHostName()}.local",
            IntPtr.Zero,
            IntPtr.Zero,
            checked((ushort)port),
            0,
            0,
            (uint)keys.Length,
            keys,
            values);
        if (_instance == IntPtr.Zero) return false;

        var request = new RegisterRequest
        {
            Version = QueryRequestVersion1,
            ServiceInstance = _instance,
            Callback = Marshal.GetFunctionPointerForDelegate(_callback),
        };
        _request = Marshal.AllocHGlobal(Marshal.SizeOf<RegisterRequest>());
        Marshal.StructureToPtr(request, _request, fDeleteOld: false);

        var completion = _completion = new TaskCompletionSource<uint>(TaskCreationOptions.RunContinuationsAsynchronously);
        if (DnsServiceRegister(_request, IntPtr.Zero) != RequestPending)
        {
            Free();
            return false;
        }

        _registered = true;
        try
        {
            return await completion.Task.WaitAsync(CallbackWait) == 0;
        }
        catch (TimeoutException)
        {
            return false;
        }
    }

    public async ValueTask DisposeAsync()
    {
        if (!_registered) return;
        _registered = false;

        var completion = _completion = new TaskCompletionSource<uint>(TaskCreationOptions.RunContinuationsAsynchronously);
        if (DnsServiceDeRegister(_request, IntPtr.Zero) != RequestPending) return;
        try
        {
            await completion.Task.WaitAsync(CallbackWait);
            Free();
        }
        catch (TimeoutException)
        {
            // Windows may still use the memory. Leaking it at shutdown is the safe choice.
        }
    }

    private void Free()
    {
        if (_request != IntPtr.Zero) Marshal.FreeHGlobal(_request);
        if (_instance != IntPtr.Zero) DnsServiceFreeInstance(_instance);
        _request = _instance = IntPtr.Zero;
    }

    private void OnComplete(uint status, IntPtr context, IntPtr instance)
    {
        // The callback receives its own copy, which must be freed.
        if (instance != IntPtr.Zero) DnsServiceFreeInstance(instance);
        _completion?.TrySetResult(status);
    }

    [UnmanagedFunctionPointer(CallingConvention.Winapi)]
    private delegate void RegisterComplete(uint status, IntPtr context, IntPtr instance);

    [StructLayout(LayoutKind.Sequential)]
    private struct RegisterRequest
    {
        public uint Version;
        public uint InterfaceIndex;
        public IntPtr ServiceInstance;
        public IntPtr Callback;
        public IntPtr QueryContext;
        public IntPtr Credentials;
        public int UnicastEnabled;
    }

    [DllImport("dnsapi.dll", CharSet = CharSet.Unicode, ExactSpelling = true)]
    private static extern IntPtr DnsServiceConstructInstance(
        string serviceName,
        string hostName,
        IntPtr ip4,
        IntPtr ip6,
        ushort port,
        ushort priority,
        ushort weight,
        uint propertyCount,
        [MarshalAs(UnmanagedType.LPArray, ArraySubType = UnmanagedType.LPWStr)] string[] keys,
        [MarshalAs(UnmanagedType.LPArray, ArraySubType = UnmanagedType.LPWStr)] string[] values);

    [DllImport("dnsapi.dll", ExactSpelling = true)]
    private static extern uint DnsServiceRegister(IntPtr request, IntPtr cancel);

    [DllImport("dnsapi.dll", ExactSpelling = true)]
    private static extern uint DnsServiceDeRegister(IntPtr request, IntPtr cancel);

    [DllImport("dnsapi.dll", ExactSpelling = true)]
    private static extern void DnsServiceFreeInstance(IntPtr instance);
}
