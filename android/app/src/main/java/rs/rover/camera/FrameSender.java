package rs.rover.camera;

import java.io.IOException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

final class FrameSender implements AutoCloseable {
    private static final MediaType JPEG = MediaType.get("image/jpeg");
    private static final OkHttpClient CLIENT = new OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .callTimeout(4, TimeUnit.SECONDS)
            .followRedirects(false)
            .retryOnConnectionFailure(false)
            .build();

    private final Object lock = new Object();
    private final HttpUrl endpoint;
    private final String key;
    private final Consumer<String> report;
    private final Consumer<String> fail;
    private final Thread worker = new Thread(this::sendFrames, "Rover upload");
    private boolean closed;
    private byte[] latest;
    private Call activeCall;

    FrameSender(StreamConfig config, Consumer<String> report, Consumer<String> fail) {
        endpoint = config.origin.newBuilder().addPathSegments("api/publish").build();
        key = config.key;
        this.report = report;
        this.fail = fail;
    }

    void start() {
        worker.start();
    }

    void offer(byte[] frame) {
        synchronized (lock) {
            if (closed) return;
            latest = frame;
            lock.notifyAll();
        }
    }

    private void sendFrames() {
        try {
            while (!Thread.currentThread().isInterrupted()) {
                Call call;
                synchronized (lock) {
                    while (!closed && latest == null) lock.wait();
                    if (closed) return;
                    Request request = new Request.Builder().url(endpoint)
                            .header("Authorization", "Bearer " + key)
                            .post(RequestBody.create(latest, JPEG)).build();
                    latest = null;
                    call = CLIENT.newCall(request);
                    activeCall = call;
                }
                String retryMessage;
                try (Response response = call.execute()) {
                    if (response.code() == 204) {
                        report.accept("Prenos uživo · možeš da zaključaš ekran");
                        continue;
                    }
                    if (response.code() == 401 || response.code() == 403) {
                        fail.accept("Server je odbio ključ za slanje.");
                        return;
                    }
                    if (response.code() < 500 && response.code() != 408 && response.code() != 429) {
                        fail.accept("Server nije prihvatio kadar (HTTP " + response.code() + "). Proveri adresu.");
                        return;
                    }
                    retryMessage = "Server trenutno ne prima prenos. Pokušavam ponovo…";
                } catch (IOException e) {
                    retryMessage = "Veza sa serverom je prekinuta. Pokušavam ponovo…";
                } finally {
                    synchronized (lock) {
                        activeCall = null;
                    }
                }
                report.accept(retryMessage);
                Thread.sleep(1200);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override public void close() {
        synchronized (lock) {
            closed = true;
            latest = null;
            if (activeCall != null) activeCall.cancel();
            worker.interrupt();
        }
    }
}
