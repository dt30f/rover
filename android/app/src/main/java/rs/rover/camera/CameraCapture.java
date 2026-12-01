package rs.rover.camera;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.YuvImage;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Range;
import android.util.Size;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.function.Consumer;

final class CameraCapture implements AutoCloseable {
    private final CameraManager manager;
    private final Consumer<byte[]> frameReady;
    private final Consumer<String> fail;
    private final HandlerThread thread = new HandlerThread("Rover camera");
    private final Handler handler;
    private final ByteArrayOutputStream jpeg = new ByteArrayOutputStream(64 * 1024);
    private volatile boolean closed;
    private boolean opening;
    private CameraDevice camera;
    private CameraCaptureSession session;
    private ImageReader reader;
    private byte[] nv21;
    private long nextFrame;

    CameraCapture(Context context, Consumer<byte[]> frameReady, Consumer<String> fail) {
        manager = context.getSystemService(CameraManager.class);
        this.frameReady = frameReady;
        this.fail = fail;
        thread.start();
        handler = new Handler(thread.getLooper());
    }

    void start() {
        handler.post(this::openRearCamera);
    }

    @SuppressLint("MissingPermission") // CameraService checks permission before capture.
    private void openRearCamera() {
        if (closed) return;
        try {
            for (String id : manager.getCameraIdList()) {
                CameraCharacteristics info = manager.getCameraCharacteristics(id);
                Integer facing = info.get(CameraCharacteristics.LENS_FACING);
                if (facing == null || facing != CameraCharacteristics.LENS_FACING_BACK) continue;

                StreamConfigurationMap map = info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                Size[] sizes = map == null ? null : map.getOutputSizes(ImageFormat.YUV_420_888);
                if (sizes == null) continue;
                Size size = Arrays.stream(sizes)
                        .filter(s -> s.getWidth() <= 1280 && s.getHeight() <= 1280
                                && s.getWidth() % 2 == 0 && s.getHeight() % 2 == 0)
                        .min(Comparator.comparingInt(s -> Math.abs(s.getWidth() - 640) + Math.abs(s.getHeight() - 480)))
                        .orElse(null);
                if (size == null) continue;

                Range<Integer>[] fps = info.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
                Range<Integer> frameRate = fps == null ? null : Arrays.stream(fps)
                        .min(Comparator.comparingInt(r -> Math.abs(r.getUpper() - 15) * 2 + Math.abs(r.getLower() - 15)))
                        .orElse(null);
                nv21 = new byte[size.getWidth() * size.getHeight() * 3 / 2];
                reader = ImageReader.newInstance(size.getWidth(), size.getHeight(), ImageFormat.YUV_420_888, 3);
                reader.setOnImageAvailableListener(this::captureFrame, handler);
                manager.openCamera(id, callbacks(frameRate), handler);
                opening = true;
                return;
            }
            fail.accept("Zadnja kamera nije dostupna.");
        } catch (CameraAccessException | RuntimeException e) {
            fail.accept("Zadnja kamera se ne može otvoriti. Proveri dozvolu i da li je kamera slobodna.");
        }
    }

    private CameraDevice.StateCallback callbacks(Range<Integer> frameRate) {
        return new CameraDevice.StateCallback() {
            @Override public void onOpened(CameraDevice device) {
                opening = false;
                camera = device;
                if (closed) {
                    release();
                    return;
                }
                startSession(frameRate);
            }

            @Override public void onDisconnected(CameraDevice device) {
                cameraLost(device, "Kamera je prekinula vezu. Pokreni prenos ponovo.");
            }

            @Override public void onError(CameraDevice device, int error) {
                cameraLost(device, "Kamera je prijavila grešku (" + error + "). Pokreni prenos ponovo.");
            }
        };
    }

    private void cameraLost(CameraDevice device, String reason) {
        opening = false;
        device.close();
        camera = null;
        if (closed) release();
        else fail.accept(reason);
    }

    @SuppressWarnings("deprecation") // This overload supports Android 8.
    private void startSession(Range<Integer> frameRate) {
        try {
            CaptureRequest.Builder request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            request.addTarget(reader.getSurface());
            if (frameRate != null) request.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, frameRate);
            camera.createCaptureSession(Collections.singletonList(reader.getSurface()), new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession configured) {
                    if (closed) {
                        configured.close();
                        return;
                    }
                    session = configured;
                    try {
                        session.setRepeatingRequest(request.build(), null, handler);
                    } catch (CameraAccessException | RuntimeException e) {
                        fail.accept("Kamera nije mogla da započne snimanje.");
                    }
                }

                @Override public void onConfigureFailed(CameraCaptureSession configured) {
                    configured.close();
                    if (!closed) fail.accept("Kamera ne podržava izabrani način snimanja.");
                }
            }, handler);
        } catch (CameraAccessException | RuntimeException e) {
            fail.accept("Kamera nije mogla da pripremi prenos.");
        }
    }

    private void captureFrame(ImageReader source) {
        if (closed) return;
        try (Image image = source.acquireLatestImage()) {
            long now = SystemClock.elapsedRealtime();
            if (image == null || now < nextFrame) return;
            nextFrame = Math.max(nextFrame + 100, now + 33);
            int width = image.getWidth();
            int height = image.getHeight();
            Image.Plane[] planes = image.getPlanes();
            copyPlane(planes[0], width, height, 0, 1);
            copyPlane(planes[2], width / 2, height / 2, width * height, 2);
            copyPlane(planes[1], width / 2, height / 2, width * height + 1, 2);
            jpeg.reset();
            YuvImage yuv = new YuvImage(nv21, ImageFormat.NV21, width, height, null);
            if (yuv.compressToJpeg(new Rect(0, 0, width, height), 65, jpeg)) {
                frameReady.accept(jpeg.toByteArray());
            }
        } catch (RuntimeException e) {
            if (!closed) fail.accept("Kadar sa kamere nije mogao da se obradi.");
        }
    }

    private void copyPlane(Image.Plane plane, int width, int height, int offset, int step) {
        ByteBuffer buffer = plane.getBuffer();
        int start = buffer.position();
        int pixelStride = plane.getPixelStride();
        for (int row = 0; row < height; row++) {
            int from = start + row * plane.getRowStride();
            if (step == 1 && pixelStride == 1) {
                buffer.position(from);
                buffer.get(nv21, offset, width);
                offset += width;
            } else {
                for (int column = 0; column < width; column++) {
                    nv21[offset] = buffer.get(from + column * pixelStride);
                    offset += step;
                }
            }
        }
    }

    @Override public void close() {
        closed = true;
        handler.post(this::release);
    }

    private void release() {
        if (session != null) session.close();
        if (camera != null) camera.close();
        if (reader != null) reader.close();
        session = null;
        camera = null;
        reader = null;
        if (!opening) thread.quitSafely();
    }
}
