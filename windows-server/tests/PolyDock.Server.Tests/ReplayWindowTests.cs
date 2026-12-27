namespace PolyDock.Server.Tests;

public class ReplayWindowTests
{
    [Fact]
    public void Accepts_each_sequence_once_even_out_of_order()
    {
        var window = new ReplayWindow();

        Assert.True(window.TryAccept(5));
        Assert.True(window.TryAccept(3));
        Assert.True(window.TryAccept(4));
        Assert.False(window.TryAccept(3));
        Assert.False(window.TryAccept(5));
    }

    [Fact]
    public void Remembers_exactly_1024_packets()
    {
        var window = new ReplayWindow();
        Assert.True(window.TryAccept(2000));

        Assert.True(window.TryAccept(2000 - 1023));
        Assert.False(window.TryAccept(2000 - 1024));
    }

    [Fact]
    public void Reuses_slots_cleanly_after_the_window_advances()
    {
        var window = new ReplayWindow();
        for (uint sequence = 0; sequence < 1024; sequence++) Assert.True(window.TryAccept(sequence));

        Assert.True(window.TryAccept(1500));

        Assert.True(window.TryAccept(1030));   // shares a slot with 6, which was seen
        Assert.False(window.TryAccept(1000));  // still inside the window and already seen
    }

    [Fact]
    public void Survives_a_jump_far_past_the_window()
    {
        var window = new ReplayWindow();
        window.TryAccept(1);

        Assert.True(window.TryAccept(1_000_000));
        Assert.True(window.TryAccept(999_425));  // would share slot with 1
        Assert.False(window.TryAccept(1));
    }
}
