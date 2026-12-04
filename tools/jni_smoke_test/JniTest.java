import studio.unwritten.app.llm.LlamaNative;
import java.nio.charset.StandardCharsets;
public class JniTest {
    public static void main(String[] a) {
        System.load(System.getProperty("lib"));
        LlamaNative n = new LlamaNative();
        System.out.println("system: " + n.systemInfo());
        long bad = n.load("/nonexistent.gguf", 512, 2, true);
        System.out.println("missing model handle = " + bad + " (expected 0)");
        long h = n.load("tiny.gguf", 512, 2, true);
        if (h == 0) throw new RuntimeException("load failed");
        System.out.println("ctx = " + n.contextSize(h) + ", tokens(\"Enron money\") = " + n.countTokens(h, "Enron money".getBytes(StandardCharsets.UTF_8)));
        byte[] tpl = n.applyTemplate(h, new String[]{"system", "user"}, new byte[][]{"You are a writer.".getBytes(), "Write a hook. Ünïcödé €".getBytes(StandardCharsets.UTF_8)});
        System.out.println("template:\n" + new String(tpl, StandardCharsets.UTF_8));
        final int[] chunks = {0};
        LlamaNative.TokenCallback cb = c -> { chunks[0]++; return true; };
        byte[] out = n.generate(h, tpl, 40, 0.8f, 0.9f, 42, new byte[][]{"<|im_end|>".getBytes()}, cb);
        long[] st = n.lastStats(h);
        System.out.println("generated " + st[1] + " tokens from " + st[0] + " prompt tokens in " + st[2] + " ms, callbacks=" + chunks[0] + ", error=" + st[4] + ", bytes=" + out.length);
        byte[] out2 = n.generate(h, tpl, 20, 0f, 1f, -1, null, null);
        System.out.println("greedy run ok, " + n.lastStats(h)[1] + " tokens");
        n.free(h);
        System.out.println("JNI SMOKE TEST PASSED");
    }
}
