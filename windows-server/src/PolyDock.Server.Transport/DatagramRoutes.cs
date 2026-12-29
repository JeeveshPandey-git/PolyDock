using System.Net;
using System.Net.Sockets;
using PolyDock.Server.Protocol;

namespace PolyDock.Server.Transport;

/// <summary>Replies to the address the phone's last authenticated datagram came from.</summary>
internal sealed class UdpRoute(Socket socket, SocketAddress destination) : IDatagramRoute
{
    public bool Matches(SocketAddress address) => destination.Equals(address);

    public static UdpRoute To(Socket socket, SocketAddress address)
    {
        // The receive loop reuses its SocketAddress, so keep a copy.
        var copy = new SocketAddress(address.Family, address.Size);
        address.Buffer[..address.Size].CopyTo(copy.Buffer);
        return new UdpRoute(socket, copy);
    }

    public async ValueTask SendAsync(ReadOnlyMemory<byte> datagram, CancellationToken cancellationToken)
    {
        try
        {
            await socket.SendToAsync(datagram, SocketFlags.None, destination, cancellationToken);
        }
        catch (Exception exception) when (exception is SocketException or ObjectDisposedException)
        {
            // Datagrams may be lost; a dead route is replaced by the next one that arrives.
        }
    }
}

/// <summary>Frames datagrams onto a USB tunnel connection.</summary>
internal sealed class TunnelRoute(Stream stream) : IDatagramRoute
{
    private readonly SemaphoreSlim _writing = new(1, 1);

    public async ValueTask SendAsync(ReadOnlyMemory<byte> datagram, CancellationToken cancellationToken)
    {
        // PROTOCOL.md section 7: drop stale datagrams instead of buffering them.
        if (!await _writing.WaitAsync(0, cancellationToken)) return;
        try
        {
            await TunnelFraming.WriteAsync(stream, datagram, cancellationToken);
        }
        catch (Exception exception) when (exception is IOException or ObjectDisposedException)
        {
            // The reader notices the closed connection and removes this route.
        }
        finally
        {
            _writing.Release();
        }
    }
}
