using QRCoder;

namespace PolyDock.Server;

internal static class QrImage
{
    /// <summary>A PNG with the standard white quiet zone around it.</summary>
    public static byte[] Png(string text)
    {
        using var generator = new QRCodeGenerator();
        using var data = generator.CreateQrCode(text, QRCodeGenerator.ECCLevel.M);
        using var code = new PngByteQRCode(data);
        return code.GetGraphic(8);
    }
}
