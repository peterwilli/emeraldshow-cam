package show.emerald.cam;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.*;
import android.media.Image;
import android.media.ImageReader;
import android.os.*;
import android.util.Size;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.util.*;

public class MainActivity extends Activity {
    private TextureView preview;
    private TextView status;
    private HandlerThread thread;
    private Handler cameraHandler;
    private CameraDevice camera;
    private CameraCaptureSession session;
    private CaptureRequest.Builder capture;
    private Rect activeArea;
    private float maxZoom = 1f;
    private float zoom = 1f;
    private boolean flashAvailable;
    private boolean torch;
    private ImageReader reader;
    private volatile Frame frame;

    private static final class Frame {
        final byte[] jpeg;
        final long timestampUs = SystemClock.elapsedRealtimeNanos() / 1000;

        Frame(byte[] jpeg) { this.jpeg = jpeg; }
    }
    private Handler mainHandler;
    private Surface previewSurface;
    private final Set<Socket> clients = new HashSet<>();
    private ServerSocket server;
    private int facing = CameraCharacteristics.LENS_FACING_BACK;
    private volatile int generation;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        mainHandler = new Handler(Looper.getMainLooper());
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
        status = new TextView(this); status.setPadding(24,24,24,24);
        status.setText("EmeraldShow Cam\nUSB: enable USB debugging, connect to OBS and select MJPEG.\nListening on port 4747 while this screen is open.");
        root.addView(status);
        preview = new TextureView(this); root.addView(preview, new LinearLayout.LayoutParams(-1, 0, 1));
        Button flip = new Button(this); flip.setText("Switch camera");
        flip.setOnClickListener(v -> { facing = facing == CameraCharacteristics.LENS_FACING_BACK ? CameraCharacteristics.LENS_FACING_FRONT : CameraCharacteristics.LENS_FACING_BACK; closeCamera(); openCamera(); });
        root.addView(flip); setContentView(root);
        preview.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            public void onSurfaceTextureAvailable(SurfaceTexture t,int w,int h) { openCamera(); }
            public void onSurfaceTextureSizeChanged(SurfaceTexture t,int w,int h) { }
            public boolean onSurfaceTextureDestroyed(SurfaceTexture t) { closeCamera(); return true; }
            public void onSurfaceTextureUpdated(SurfaceTexture t) { }
        });
    }
    @Override protected void onResume() {
        super.onResume(); thread = new HandlerThread("camera"); thread.start(); cameraHandler = new Handler(thread.getLooper());
        startServer();
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) requestPermissions(new String[]{Manifest.permission.CAMERA}, 1);
        else if (preview.isAvailable()) openCamera();
    }
    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == 1 && results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) openCamera();
        else status.setText("Camera permission is needed to stream.");
    }
    @Override protected void onPause() {
        stopServer();
        closeCamera(); if (thread != null) { thread.quitSafely(); thread = null; cameraHandler = null; }
        super.onPause();
    }
    private void error(String msg) { runOnUiThread(() -> status.setText("EmeraldShow Cam\n" + msg)); }
    private void closeCamera() {
        generation++; frame = null;
        capture = null;
        torch = false;
        zoom = 1f;
        if (session != null) { session.close(); session = null; }
        if (camera != null) { camera.close(); camera = null; }
        if (reader != null) { reader.close(); reader = null; }
        if (previewSurface != null) { previewSurface.release(); previewSurface = null; }
    }
    private void openCamera() {
        if (cameraHandler == null || !preview.isAvailable() || checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED || reader != null) return;
        final int current = ++generation;
        try {
            CameraManager manager = (CameraManager)getSystemService(CAMERA_SERVICE); String id = null;
            for (String candidate : manager.getCameraIdList()) {
                Integer lens = manager.getCameraCharacteristics(candidate).get(CameraCharacteristics.LENS_FACING);
                if (lens != null && lens == facing) { id = candidate; break; }
            }
            if (id == null) { error("No matching camera found."); return; }
            CameraCharacteristics characteristics = manager.getCameraCharacteristics(id);
            activeArea = characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
            Float limit = characteristics.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
            maxZoom = activeArea == null || limit == null ? 1f : Math.max(1f, limit);
            flashAvailable = Boolean.TRUE.equals(characteristics.get(CameraCharacteristics.FLASH_INFO_AVAILABLE));
            Size[] sizes = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP).getOutputSizes(ImageFormat.JPEG);
            Size selected = sizes[0]; long best = Long.MAX_VALUE;
            for (Size s : sizes) { long score = Math.abs(s.getWidth()-1280) + Math.abs(s.getHeight()-720); if (score < best) { best = score; selected = s; } }
            final Size size = selected;
            reader = ImageReader.newInstance(size.getWidth(), size.getHeight(), ImageFormat.JPEG, 2);
            reader.setOnImageAvailableListener(r -> { try (Image image = r.acquireLatestImage()) { if (image != null) { ByteBuffer b = image.getPlanes()[0].getBuffer(); byte[] bytes = new byte[b.remaining()]; b.get(bytes); if (current == generation) frame = new Frame(bytes); } } catch (IllegalStateException ignored) { } }, cameraHandler);
            manager.openCamera(id, new CameraDevice.StateCallback() {
                public void onOpened(CameraDevice d) {
                    if (current != generation) { d.close(); return; } camera = d;
                    try {
                        SurfaceTexture texture = preview.getSurfaceTexture(); texture.setDefaultBufferSize(size.getWidth(), size.getHeight());
                        Surface surface = previewSurface = new Surface(texture); Surface jpeg = reader.getSurface();
                        d.createCaptureSession(Arrays.asList(surface, jpeg), new CameraCaptureSession.StateCallback() {
                            public void onConfigured(CameraCaptureSession s) {
                                if (current != generation) { s.close(); return; } session = s;
                                try { CaptureRequest.Builder request = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW); request.addTarget(surface); request.addTarget(jpeg); request.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO); s.setRepeatingRequest(request.build(), null, cameraHandler); capture = request; }
                                catch (CameraAccessException | IllegalStateException e) { error("Camera start failed: " + e.getMessage()); }
                            }
                            public void onConfigureFailed(CameraCaptureSession s) { error("Camera configuration failed."); }
                        }, mainHandler);
                    } catch (CameraAccessException | IllegalStateException e) { error("Camera start failed: " + e.getMessage()); }
                }
                public void onDisconnected(CameraDevice d) { d.close(); if (camera == d) closeCamera(); }
                public void onError(CameraDevice d, int code) { d.close(); if (camera == d) closeCamera(); error("Camera error " + code); }
            }, mainHandler);
        } catch (Exception e) { closeCamera(); error("Camera unavailable: " + e.getMessage()); }
    }
    private synchronized void stopServer() {
        if (server != null) {
            try { server.close(); } catch (IOException ignored) { }
            server = null;
        }
        for (Socket client : clients) {
            try { client.close(); } catch (IOException ignored) { }
        }
        clients.clear();
    }

    private synchronized void startServer() {
        try {
            ServerSocket listener = new ServerSocket();
            listener.setReuseAddress(true);
            try {
                listener.bind(new InetSocketAddress("127.0.0.1", 4747), 8);
            } catch (IOException e) {
                listener.close();
                throw e;
            }
            server = listener;
            new Thread(() -> acceptClients(listener), "usb-listener").start();
        } catch (IOException e) {
            error("Could not listen on USB port 4747: " + e.getMessage());
        }
    }

    private void acceptClients(ServerSocket listener) {
        try {
            while (!listener.isClosed()) {
                Socket client = listener.accept();
                synchronized (this) {
                    if (server != listener || clients.size() >= 8) {
                        client.close();
                        continue;
                    }
                    clients.add(client);
                }
                new Thread(() -> {
                    try {
                        serve(client);
                    } finally {
                        synchronized (this) { clients.remove(client); }
                    }
                }, "usb-client").start();
            }
        } catch (IOException e) {
            if (!listener.isClosed()) error("USB listener stopped: " + e.getMessage());
        }
    }

    private void serve(Socket client) {
        try (Socket socket = client) {
            socket.setSoTimeout(3000); InputStream in = socket.getInputStream(); ByteArrayOutputStream request = new ByteArrayOutputStream();
            // OBS sends its video request without a newline; it ends with a slash.
            while (request.size() < 8192) { int b = in.read(); if (b < 0) return; request.write(b); String s = request.toString("US-ASCII"); if ((s.startsWith("GET /v5/video/") && s.matches(".*/nonce/[0-9]+/$")) || s.equals("GET /ping") || s.contains("\r\n\r\n")) break; }
            String req = request.toString("US-ASCII"); OutputStream raw = socket.getOutputStream();
            if (!req.startsWith("GET /v5/video/jpg/")) {
                serveHttp(req, raw);
                return;
            }
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(raw));
            Frame last = null;
            while (!socket.isClosed()) {
                Frame next = frame;
                if (next == null || next == last) {
                    Thread.sleep(10);
                    continue;
                }
                out.writeLong(next.timestampUs);
                out.writeInt(next.jpeg.length);
                out.write(next.jpeg);
                out.flush();
                last = next;
            }
        } catch (IOException | InterruptedException ignored) { }
    }
    private void serveHttp(String request, OutputStream out) throws IOException, InterruptedException {
        String[] lines = request.split("\r\n");
        String[] parts = lines[0].split(" ");
        String path = parts.length >= 2 ? parts[1] : "";
        boolean get = "GET".equals(parts[0]);
        if (get && "/".equals(path)) {
            try (InputStream asset = getAssets().open("controls.html")) {
                ByteArrayOutputStream page = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                for (int count; (count = asset.read(buffer)) != -1;) page.write(buffer, 0, count);
                respond(out, "200 OK", "text/html; charset=utf-8", page.toByteArray());
            }
        } else if (get && "/api/state".equals(path)) {
            cameraCommand(out, null);
        } else if ("POST".equals(parts[0]) && path.startsWith("/api/control?")) {
            boolean allowed = false;
            for (String line : lines) allowed |= line.equalsIgnoreCase("X-Emerald-Control: 1");
            if (allowed) cameraCommand(out, path.substring("/api/control?".length()));
            else json(out, "403 Forbidden", "{\"error\":\"Control header required\"}");
        } else if ("/ping".equals(path) || path.startsWith("/v1/tally/")) {
            respond(out, "200 OK", "text/plain", new byte[0]);
        } else {
            json(out, "404 Not Found", "{\"error\":\"Unknown endpoint\"}");
        }
    }

    private void cameraCommand(OutputStream out, String command) throws IOException, InterruptedException {
        java.util.concurrent.FutureTask<String> task =
                new java.util.concurrent.FutureTask<>(() -> {
                    if (command != null) applyControl(command);
                    boolean ready = capture != null;
                    return "{\"ready\":" + ready + ",\"flash\":" + (ready && flashAvailable)
                            + ",\"torch\":" + torch + ",\"zoom\":" + zoom
                            + ",\"maxZoom\":" + (ready ? maxZoom : 1f) + "}";
                });
        mainHandler.post(task);
        try {
            json(out, "200 OK", task.get(2, java.util.concurrent.TimeUnit.SECONDS));
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof IllegalArgumentException) {
                json(out, "400 Bad Request", "{\"error\":\"Invalid or unsupported camera control\"}");
            } else {
                json(out, "503 Service Unavailable", "{\"error\":\"Camera control unavailable\"}");
            }
        } catch (java.util.concurrent.TimeoutException e) {
            task.cancel(false);
            json(out, "503 Service Unavailable", "{\"error\":\"Camera is busy\"}");
        }
    }

    private void applyControl(String command) throws CameraAccessException {
        if (capture == null) throw new IllegalStateException("Camera is not ready");
        boolean nextTorch = torch;
        float nextZoom = zoom;
        if ("torch=1".equals(command) || "torch=0".equals(command)) {
            if (!flashAvailable) throw new IllegalArgumentException("No torch");
            nextTorch = "torch=1".equals(command);
        } else if (command.startsWith("zoom=")) {
            nextZoom = Float.parseFloat(command.substring(5));
            if (!(nextZoom >= 1f && nextZoom <= maxZoom)) throw new IllegalArgumentException("Invalid zoom");
        } else {
            throw new IllegalArgumentException("Unknown control");
        }
        try {
            setControls(nextTorch, nextZoom);
            session.setRepeatingRequest(capture.build(), null, cameraHandler);
            torch = nextTorch;
            zoom = nextZoom;
        } catch (CameraAccessException | RuntimeException e) {
            setControls(torch, zoom);
            throw e;
        }
    }

    private void setControls(boolean light, float ratio) {
        if (flashAvailable) {
            capture.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
            capture.set(CaptureRequest.FLASH_MODE, light ? CaptureRequest.FLASH_MODE_TORCH : CaptureRequest.FLASH_MODE_OFF);
        }
        if (activeArea != null) {
            int width = Math.round(activeArea.width() / ratio);
            int height = Math.round(activeArea.height() / ratio);
            int left = activeArea.left + (activeArea.width() - width) / 2;
            int top = activeArea.top + (activeArea.height() - height) / 2;
            capture.set(CaptureRequest.SCALER_CROP_REGION, new Rect(left, top, left + width, top + height));
        }
    }

    private static void json(OutputStream out, String status, String body) throws IOException {
        respond(out, status, "application/json", body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static void respond(OutputStream out, String status, String type, byte[] body) throws IOException {
        String headers = "HTTP/1.1 " + status + "\r\nContent-Type: " + type
                + "\r\nContent-Length: " + body.length
                + "\r\nCache-Control: no-store\r\nX-Frame-Options: DENY\r\nConnection: close\r\n\r\n";
        out.write(headers.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
    }

}
