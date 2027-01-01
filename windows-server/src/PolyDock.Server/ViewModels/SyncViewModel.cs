using System.Collections.ObjectModel;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.Windows.Input;
using PolyDock.Server.Modules.Sync;

namespace PolyDock.Server.ViewModels;

public sealed record TransferRow(
    ulong Id, uint SessionId, string Title, string Detail, double Percent, bool CanCancel);

/// <summary>The clipboard and file transfer tab. Members are used from the UI thread only.</summary>
public sealed class SyncViewModel : ObservableObject
{
    private readonly AppHost _host;
    private string _notice = "";

    public SyncViewModel(AppHost host, Action<Action> dispatch)
    {
        _host = host;
        SendFileCommand = new RelayCommand(_ => _ = SendFilesAsync());
        SendClipboardCommand = new RelayCommand(_ => _ = SendClipboardAsync());
        CancelCommand = new RelayCommand(row =>
        {
            if (row is TransferRow transfer) _ = _host.Sync.CancelAsync(transfer.Id, transfer.SessionId);
        });
        OpenFolderCommand = new RelayCommand(_ => OpenFolder());
        ChangeFolderCommand = new RelayCommand(_ => ChangeFolder());
        host.Sync.TransfersChanged += () => dispatch(Refresh);
        Refresh();
    }

    public ObservableCollection<TransferRow> Transfers { get; } = [];

    public ICommand SendFileCommand { get; }

    public ICommand SendClipboardCommand { get; }

    public ICommand CancelCommand { get; }

    public ICommand OpenFolderCommand { get; }

    public ICommand ChangeFolderCommand { get; }

    public bool ClipboardEnabled
    {
        get => _host.Settings.ClipboardSyncEnabled;
        set
        {
            _host.SetSyncEnabled(value, FilesEnabled);
            Raise();
        }
    }

    public bool FilesEnabled
    {
        get => _host.Settings.FileTransferEnabled;
        set
        {
            _host.SetSyncEnabled(ClipboardEnabled, value);
            Raise();
        }
    }

    public string ReceiveFolder => _host.ReceiveFolder;

    public string Notice { get => _notice; private set => Set(ref _notice, value); }

    public bool HasNoTransfers => Transfers.Count == 0;

    private async Task SendClipboardAsync()
    {
        var sent = await _host.Sync.SendClipboardAsync();
        Notice = sent ? "Clipboard sent." : "Nothing sent: connect a phone, turn sync on and copy some text.";
    }

    private async Task SendFilesAsync()
    {
        var dialog = new Microsoft.Win32.OpenFileDialog { Multiselect = true, Title = "Send to phone" };
        if (dialog.ShowDialog() != true) return;
        foreach (var path in dialog.FileNames)
        {
            try
            {
                Notice = $"Preparing {Path.GetFileName(path)}…";
                var asked = await _host.Sync.SendFileAsync(path);
                Notice = asked > 0
                    ? "Accept the file on your phone."
                    : "Nothing sent: connect a phone and turn file transfer on.";
            }
            catch (Exception exception) when (exception is IOException or UnauthorizedAccessException)
            {
                Notice = $"Could not send: {exception.Message}";
            }
        }
    }

    private void OpenFolder()
    {
        try
        {
            Directory.CreateDirectory(ReceiveFolder);
            Process.Start(new ProcessStartInfo(ReceiveFolder) { UseShellExecute = true });
        }
        catch (Exception exception) when (exception is IOException or UnauthorizedAccessException
            or System.ComponentModel.Win32Exception)
        {
            Notice = $"Could not open the folder: {exception.Message}";
        }
    }

    private void ChangeFolder()
    {
        var dialog = new Microsoft.Win32.OpenFolderDialog { Title = "Folder for received files" };
        if (dialog.ShowDialog() != true) return;
        _host.SetReceiveFolder(dialog.FolderName);
        Raise(nameof(ReceiveFolder));
    }

    private void Refresh()
    {
        Transfers.Clear();
        foreach (var transfer in _host.Sync.Transfers)
        {
            var percent = transfer.Size == 0
                ? (transfer.State == TransferState.Completed ? 100 : 0)
                : transfer.Done * 100.0 / transfer.Size;
            var state = transfer.State switch
            {
                TransferState.Offered => "Waiting for the phone",
                TransferState.Transferring => string.Create(
                    CultureInfo.CurrentCulture, $"{percent:0}% of {Size(transfer.Size)}"),
                TransferState.Completed => $"Done, {Size(transfer.Size)}",
                _ => transfer.Reason ?? "Stopped",
            };
            Transfers.Add(new TransferRow(
                transfer.Id, transfer.SessionId,
                $"{(transfer.Incoming ? "From phone" : "To phone")}: {transfer.Name}",
                state, percent, transfer.IsActive));
        }

        Raise(nameof(HasNoTransfers));
    }

    private static string Size(long bytes) => bytes switch
    {
        < 1024 => $"{bytes} B",
        < 1024 * 1024 => string.Create(CultureInfo.CurrentCulture, $"{bytes / 1024.0:0.#} KB"),
        < 1024L * 1024 * 1024 => string.Create(CultureInfo.CurrentCulture, $"{bytes / 1048576.0:0.#} MB"),
        _ => string.Create(CultureInfo.CurrentCulture, $"{bytes / 1073741824.0:0.##} GB"),
    };
}
