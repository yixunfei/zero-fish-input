import dev.zeroinput.ime.core.stego.StegoOperationGate;
import dev.zeroinput.ime.localmodel.LocalModelExecutor;
import dev.zeroinput.ime.localmodel.LocalModelExecutor.Task;
import java.io.File;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import kotlin.Unit;

/** Dedicated process, never packaged into a sender, receiver or application. */
public final class FreshLifecycle {
    private static final String ID = "qwen3-0-6b";
    private static final String OPENING = "## 整理书桌\n书桌靠窗。怎样利用自然光？";
    private final String probe, weights;

    private FreshLifecycle(String probe, String weights) {
        this.probe = probe;
        this.weights = weights;
    }

    private static void check(boolean ok) {
        if (!ok) throw new IllegalStateException("Public lifecycle check failed");
    }

    private static String prompt(PublicPredictor model) throws Exception {
        return model.header(new PublicPredictor.Section(OPENING, new int[0], new int[0]), false);
    }

    private void stop(LocalModelExecutor worker, Task.Stop expected) throws Exception {
        StegoOperationGate gate = new StegoOperationGate(() -> System.nanoTime() / 1_000_000);
        gate.open();
        long token = gate.begin();
        CompletableFuture<Task> sent = new CompletableFuture<>();
        CompletableFuture<Task.Stop> released = new CompletableFuture<>();
        byte[] late = {1};
        var handle = worker.submitCarrier(ID, gate.remainingMillis(), (task, output) -> {
            released.complete(output == null && worker.activeModelId() == null ? task.getStopReason() : null);
            return Unit.INSTANCE;
        }, task -> {
            try {
                PublicPredictor model = FreshTrial.openPredictor(probe, weights, task, true, () -> {});
                try (model) {
                    // Force a read on the native pipe even when stop wins the scheduling race.
                    model.predictRow(prompt(model), () -> sent.complete(task));
                    throw new IllegalStateException("Prediction returned before stop");
                } catch (java.io.IOException | IllegalArgumentException interrupted) {
                    if (!task.getCancelled() || interrupted.getSuppressed().length != 0) throw interrupted;
                }
                check(!model.running());
                return late;
            } catch (Exception failure) {
                sent.completeExceptionally(failure);
                released.completeExceptionally(failure);
                return null;
            }
        });
        check(handle != null);
        Task task = sent.get(20, TimeUnit.SECONDS);
        check(ID.equals(worker.activeModelId()) && !task.getCancelled());
        check(worker.submitText(ID, 1000, (t, r) -> Unit.INSTANCE, t -> Unit.INSTANCE) == null);
        long start = System.nanoTime();
        gate.close();
        switch (expected) {
            case CANCELLED -> handle.cancel();
            case TIMEOUT -> task.expire();
            case LOW_MEMORY -> task.checkMemory(() -> true);
        }
        check(released.get(5, TimeUnit.SECONDS) == expected);
        check(late[0] == 0 && !gate.complete(token, true));
        long elapsed = (System.nanoTime() - start) / 1_000_000;
        System.out.println(expected.name() + " " + elapsed);
    }

    private void restart(LocalModelExecutor worker) throws Exception {
        CompletableFuture<Boolean> done = new CompletableFuture<>();
        check(worker.submitCarrier(ID, 60_000, (task, output) -> {
            done.complete(!task.getCancelled() && worker.activeModelId() == null &&
                    output != null && output.length == 1 && output[0] == 1);
            return Unit.INSTANCE;
        }, task -> {
            try (var model = FreshTrial.openPredictor(probe, weights, task, true, () -> {})) {
                String row = model.predictRow(prompt(model), null);
                check(row.startsWith("end=0 ") && row.split(" ").length == 65);
                return new byte[]{1};
            } catch (Exception failure) {
                done.completeExceptionally(failure);
                return null;
            }
        }) != null);
        check(done.get(65, TimeUnit.SECONDS));
        System.out.println("RESTARTED");
    }

    public static void main(String[] args) throws Exception {
        check(args.length == 0 || args.length == 2);
        var test = args.length == 0 ? new FreshLifecycle("./probe", "public.gguf")
                                    : new FreshLifecycle(args[0], args[1]);
        PublicPredictor.checkModel(new File(test.weights));
        try (var worker = new LocalModelExecutor()) {
            for (Task.Stop reason : Task.Stop.values()) test.stop(worker, reason);
            test.restart(worker);
        }
    }
}
