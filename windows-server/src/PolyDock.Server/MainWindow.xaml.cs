using System.Windows;

namespace PolyDock.Server;

public partial class MainWindow : Window
{
    public MainWindow()
    {
        InitializeComponent();
        Title = "PolyDock";
        VersionText.Text = AppVersion.DisplayString;
    }
}
