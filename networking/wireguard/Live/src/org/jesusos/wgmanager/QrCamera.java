package org.jesusos.wgmanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.ImageFormat;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.OutputConfiguration;
import android.hardware.camera2.params.SessionConfiguration;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Size;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.function.Consumer;

/** Camera and preview belong only to the visible scan dialog. No image is saved. */
final class QrCamera extends CameraDevice.StateCallback implements SurfaceHolder.Callback {
    private final Activity activity;
    private final Consumer<String> result;
    private final SurfaceView preview;
    private final AlertDialog dialog;
    private final HandlerThread worker = new HandlerThread("QR decoder");
    private CameraDevice device;
    private ImageReader reader;
    private boolean closed;
    private long nextFrame;

    QrCamera(Activity activity, Consumer<String> result) {
        this.activity = activity;
        this.result = result;
        View frame = activity.getLayoutInflater().inflate(R.layout.scanner, null);
        preview = frame.findViewById(R.id.preview);
        preview.setSecure(true);
        dialog =
                new AlertDialog.Builder(activity)
                        .setTitle(R.string.scan)
                        .setView(frame)
                        .setNegativeButton(R.string.cancel, null)
                        .create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setOnDismissListener(d -> close());
        preview.getHolder().addCallback(this);
    }

    void show() {
        worker.start();
        dialog.show();
        dialog.getWindow()
                .setLayout(
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.MATCH_PARENT);
    }

    void close() {
        if (closed) return;
        closed = true;
        dialog.dismiss();
        if (device != null) device.close();
        if (reader != null) {
            reader.setOnImageAvailableListener(null, null);
            new Handler(worker.getLooper()).post(reader::close);
        }
        worker.quitSafely();
    }

    private void finish(String value) {
        if (closed || !dialog.isShowing()) return;
        close();
        result.accept(value);
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        if (closed) return;
        CameraManager cameras = activity.getSystemService(CameraManager.class);
        try {
            String chosen = null;
            Size size = null;
            for (String id : cameras.getCameraIdList()) {
                CameraCharacteristics info = cameras.getCameraCharacteristics(id);
                StreamConfigurationMap formats =
                        info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                if (formats == null) continue;
                Size[] sizes = formats.getOutputSizes(ImageFormat.YUV_420_888);
                Size[] previews = formats.getOutputSizes(SurfaceHolder.class);
                if (sizes == null || previews == null) continue;
                Size candidate = null;
                for (Size s : sizes) {
                    if (s.getWidth() <= 1280
                            && s.getHeight() <= 960
                            && (candidate == null
                                    || s.getWidth() * s.getHeight()
                                            > candidate.getWidth() * candidate.getHeight())
                            && Arrays.asList(previews).contains(s)) candidate = s;
                }
                if (candidate == null) continue;
                chosen = id;
                size = candidate;
                if (Integer.valueOf(CameraCharacteristics.LENS_FACING_BACK)
                        .equals(info.get(CameraCharacteristics.LENS_FACING))) break;
            }
            if (chosen == null) {
                finish(null);
                return;
            }
            holder.setFixedSize(size.getWidth(), size.getHeight());
            reader =
                    ImageReader.newInstance(
                            size.getWidth(), size.getHeight(), ImageFormat.YUV_420_888, 2);
            reader.setOnImageAvailableListener(this::scan, new Handler(worker.getLooper()));
            cameras.openCamera(chosen, activity.getMainExecutor(), this);
        } catch (CameraAccessException | RuntimeException failure) {
            finish(null);
        }
    }

    @Override
    public void onOpened(CameraDevice camera) {
        if (closed) {
            camera.close();
            return;
        }
        device = camera;
        try {
            CaptureRequest.Builder request =
                    camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            request.addTarget(preview.getHolder().getSurface());
            request.addTarget(reader.getSurface());
            camera.createCaptureSession(
                    new SessionConfiguration(
                            SessionConfiguration.SESSION_REGULAR,
                            Arrays.asList(
                                    new OutputConfiguration(preview.getHolder().getSurface()),
                                    new OutputConfiguration(reader.getSurface())),
                            activity.getMainExecutor(),
                            new CameraCaptureSession.StateCallback() {
                                @Override
                                public void onConfigured(CameraCaptureSession session) {
                                    if (closed) return;
                                    try {
                                        session.setRepeatingRequest(request.build(), null, null);
                                    } catch (CameraAccessException | RuntimeException failure) {
                                        finish(null);
                                    }
                                }

                                @Override
                                public void onConfigureFailed(CameraCaptureSession session) {
                                    finish(null);
                                }
                            }));
        } catch (CameraAccessException | RuntimeException failure) {
            finish(null);
        }
    }

    private void scan(ImageReader source) {
        try (Image image = source.acquireLatestImage()) {
            // Drain the reader continuously but only allocate and decode five frames per second.
            if (image == null || image.getTimestamp() < nextFrame) return;
            nextFrame = image.getTimestamp() + 200_000_000L;
            int width = image.getWidth(), height = image.getHeight();
            Image.Plane y = image.getPlanes()[0];
            ByteBuffer buffer = y.getBuffer();
            byte[] luminance = new byte[width * height];
            for (int row = 0; row < height; row++) {
                buffer.position(row * y.getRowStride());
                buffer.get(luminance, row * width, width);
            }
            String value = ImportSource.camera(luminance, width, height);
            if (value != null) activity.runOnUiThread(() -> finish(value));
        } catch (RuntimeException failure) {
            activity.runOnUiThread(() -> finish(null));
        }
    }

    @Override
    public void onDisconnected(CameraDevice camera) {
        camera.close();
        finish(null);
    }

    @Override
    public void onError(CameraDevice camera, int error) {
        camera.close();
        finish(null);
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {}

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        close();
    }
}
