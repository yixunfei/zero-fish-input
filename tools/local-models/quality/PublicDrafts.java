import dev.zeroinput.ai.api.LocalTextRequest;
import dev.zeroinput.ime.localmodel.*;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import kotlin.Unit;

import static dev.zeroinput.ai.api.AiAction.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Host-only fixed public examples. Never accepts external drafts or histories. */
public final class PublicDrafts {
    private record Sample(String key, dev.zeroinput.ai.api.AiAction action, String draft, String literals) {}

    private static final List<Sample> CASES = List.of(
        new Sample("zh01", ASK, "借走了7支铅笔，还剩18支。原来一共有多少支？", "25"),
        new Sample("zh02", ASK, "海报写着「周三在南楼举行读书会，周五改在北楼」。周五在哪里？只输出楼名。", "北楼"),
        new Sample("zh03", POLISH, "小林，那个，周六你能帮忙带2把椅子到西门吗？", "小林|周六|2把|西门"),
        new Sample("zh04", POLISH, "您好，原定于9月5日14:20开始的说明会，现调整至当日15:40，地点仍在东厅，敬请知悉。", "9月5日|14:20|15:40|东厅"),
        new Sample("zh05", POLISH, "请先别发货，地址我还没确认呢。", "发货|地址"),
        new Sample("zh06", REWRITE, "小吴。周五。10:15。麻烦来南门取3箱水，行吗？", "小吴|周五|10:15|南门|3箱"),
        new Sample("zh07", REWRITE, "劳烦核实一下，试用编号是ZT-031，不是ZT-013。请勿在群内公布。", "ZT-031|ZT-013"),
        new Sample("zh08", REWRITE, "麻烦发一下这个链接 https://example.org/p?i=9&v=2 给小余，谢谢啦。", "https://example.org/p?i=9&v=2|小余"),
        new Sample("en01", ASK, "A shelf has 17 books. I remove 6 and add 3. How many are on it now?", "14"),
        new Sample("en02", ASK, "The workshop moved from Cedar Hall to Lake Hall. Return only the new venue name.", "Lake Hall"),
        new Sample("en03", POLISH, "Hey Maya, could you maybe pick up 3 blue folders on Tuesday for me?", "Maya|3|blue|Tuesday"),
        new Sample("en04", POLISH, "Dear Alex, we wish to inform you that the 13:45 briefing has been moved to 16:20 on Friday in Room B.", "Alex|13:45|16:20|Friday|Room B"),
        new Sample("en05", POLISH, "Please don't ship yet. Address still unconfirmed.", "ship|address"),
        new Sample("en06", REWRITE, "Sam. West Gate. Bring 2 chairs. Saturday at 09:10. Could you?", "Sam|West Gate|2|Saturday|09:10"),
        new Sample("en07", REWRITE, "Please verify the sample ID. It is ZT-051, not ZT-015. Do not publish it.", "ZT-051|ZT-015"),
        new Sample("en08", REWRITE, "Send this link to Jay please, thanks! https://example.org/r?x=1&y=8", "Jay|https://example.org/r?x=1&y=8")
    );

    private static Path verify(Path folder, LocalModelRelease release) throws Exception {
        for (LocalModelFile file : release.getFiles()) {
            Path path = folder.resolve(file.getName());
            if (Files.size(path) != file.getBytes()) throw new IllegalArgumentException("Model length");
            var digest = MessageDigest.getInstance("SHA-256");
            try (var input = new DigestInputStream(Files.newInputStream(path), digest)) {
                input.transferTo(OutputStream.nullOutputStream());
            }
            if (!HexFormat.of().formatHex(digest.digest()).equals(file.getSha256())) {
                throw new IllegalArgumentException("Model digest");
            }
        }
        return folder.resolve(release.getFiles().getFirst().getName());
    }

    private static String encode(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(UTF_8));
    }

    private static String run(LocalModelEntry entry, Path file, Sample sample) throws Exception {
        var release = entry.getRelease();
        var request = new LocalTextRequest(release.getId(), sample.action(), sample.draft(), List.of());
        var prompt = LlamaTextRuntimeKt.prompt(entry.getChat(), request);
        var digest = MessageDigest.getInstance("SHA-256");
        for (int i = 0; i < prompt.getParts().length; ++i) {
            digest.update((byte)(prompt.getControls()[i] ? 1 : 0));
            digest.update(prompt.getParts()[i]);
            digest.update((byte)0);
        }
        var task = new LocalModelExecutor.Task(release.getId(), true);
        long start = System.nanoTime();
        String reply = new LlamaTextRuntime().generate(file.toFile(), entry.getChat(), request, task, () -> Unit.INSTANCE);
        long nanos = System.nanoTime() - start;
        if (reply == null || reply.isBlank()) throw new IllegalStateException("No complete answer");
        return String.join("\t", release.getId(), release.getFingerprint(), sample.key(), sample.action().name(),
            encode(sample.draft()), encode(sample.literals()), HexFormat.of().formatHex(digest.digest()),
            Long.toString(nanos), encode(reply)) + "\n";
    }

    public static void main(String[] args) throws Exception {
        var models = LocalModelCatalog.INSTANCE.getEntries().stream().filter(e -> e.getChat() != null)
            .sorted(Comparator.comparingLong(e -> e.getRelease().getDownloadBytes())).toList();
        if (models.size() != 4 || args.length != 5) throw new IllegalArgumentException("New output and four model folders required");
        try (var output = Files.newBufferedWriter(Path.of(args[0]), UTF_8, StandardOpenOption.CREATE_NEW)) {
            int i = 0;
            for (var entry : models) {
                Path path = verify(Path.of(args[++i]), entry.getRelease());
                for (Sample sample : CASES) {
                    output.write(run(entry, path, sample));
                    output.flush();
                    System.out.println("Completed " + i + " " + sample.key());
                }
            }
        }
    }
}
