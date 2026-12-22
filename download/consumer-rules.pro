-keep class app.motif.download.AudioTransfer {
    public void fetch(...);
    public void tag(...);
}

# Chaquopy calls this method by its JVM name from the Python progress hook.
-keep class app.motif.download.TransferProgress {
    public void report(long, long);
}
