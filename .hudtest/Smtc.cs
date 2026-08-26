using System;
using System.IO;
using Windows.Media.Control;
using Windows.Storage.Streams;

public static class Smtc {
    static GlobalSystemMediaTransportControlsSession Session() {
        var mgr = GlobalSystemMediaTransportControlsSessionManager.RequestAsync().AsTask().GetAwaiter().GetResult();
        return mgr.GetCurrentSession();
    }
    public static int Main(string[] args) {
        var s = Session();
        if (s == null) { Console.Out.WriteLine("none"); return 0; }
        if (args.Length > 0 && args[0] != "poll") {
            if (args[0] == "next") s.TrySkipNextAsync().AsTask().GetAwaiter().GetResult();
            else if (args[0] == "prev") s.TrySkipPreviousAsync().AsTask().GetAwaiter().GetResult();
            else if (args[0] == "toggle") s.TryTogglePlayPauseAsync().AsTask().GetAwaiter().GetResult();
            Console.Out.WriteLine("ok");
            return 0;
        }
        var p = s.TryGetMediaPropertiesAsync().AsTask().GetAwaiter().GetResult();
        var pb = s.GetPlaybackInfo();
        var tl = s.GetTimelineProperties();
        string thumb = "";
        if (p.Thumbnail != null) {
            try {
                using (var st = p.Thumbnail.OpenReadAsync().AsTask().GetAwaiter().GetResult())
                using (var net = System.IO.WindowsRuntimeStreamExtensions.AsStreamForRead(st))
                using (var mem = new MemoryStream()) { net.CopyTo(mem); thumb = Convert.ToBase64String(mem.ToArray()); }
            } catch { }
        }
        var o = new StreamWriter(Console.OpenStandardOutput(), new System.Text.UTF8Encoding(false));
        o.WriteLine(string.Join("\u001f", new string[] { "ok", p.Title ?? "", p.Artist ?? "",
            pb.PlaybackStatus.ToString(), ((long)tl.Position.TotalMilliseconds).ToString(),
            ((long)(tl.EndTime - tl.StartTime).TotalMilliseconds).ToString(), thumb }));
        o.Flush();
        return 0;
    }
}
