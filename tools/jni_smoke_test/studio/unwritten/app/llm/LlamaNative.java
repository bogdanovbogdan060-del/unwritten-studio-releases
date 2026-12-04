package studio.unwritten.app.llm;
public class LlamaNative {
    public interface TokenCallback { boolean onToken(byte[] chunk); }
    public native long load(String path, int nCtx, int nThreads, boolean useMmap);
    public native void free(long h);
    public native int contextSize(long h);
    public native int countTokens(long h, byte[] text);
    public native byte[] applyTemplate(long h, String[] roles, byte[][] contents);
    public native void cancel(long h);
    public native byte[] generate(long h, byte[] prompt, int maxTokens, float temperature, float topP, int seed, byte[][] stops, Object callback);
    public native long[] lastStats(long h);
    public native String systemInfo();
}
