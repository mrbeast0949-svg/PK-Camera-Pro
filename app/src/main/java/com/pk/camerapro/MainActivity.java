package com.pk.camerapro;

import android.Manifest;
import android.content.ContentValues;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Toast;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.activity.ComponentActivity;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageCapture;
import androidx.camera.video.Recorder;
import androidx.camera.video.VideoCapture;
import androidx.camera.video.Recording;
import androidx.camera.video.VideoRecordEvent;
import androidx.camera.video.Quality;
import androidx.camera.video.QualitySelector;
import androidx.camera.video.MediaStoreOutputOptions;
import androidx.camera.video.PendingRecording;
import androidx.camera.core.ImageCaptureException;
import androidx.camera.core.Preview;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.core.content.ContextCompat;

import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.segmentation.Segmentation;
import com.google.mlkit.vision.segmentation.SegmentationMask;
import com.google.mlkit.vision.segmentation.Segmenter;
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions;
import com.google.android.gms.tasks.Tasks;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends ComponentActivity {

    private PreviewView previewView;
    private ImageCapture imageCapture;
    private VideoCapture<Recorder> videoCapture;
    private androidx.camera.core.Camera camera;
    private SeekBar zoomSlider;
    private Button videoButton;
    private TextView zoomLabel;
    private long recordingStartTime;
    private Recording activeRecording;
    private boolean isRecording = false;
    private Uri lastPhotoUri;

    private final Segmenter segmenter = Segmentation.getClient(
        new SelfieSegmenterOptions.Builder()
            .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
            .build()
    );

    private final ExecutorService executor =
        Executors.newSingleThreadExecutor();

    private final androidx.activity.result.ActivityResultLauncher<String> permission =
        registerForActivityResult(
            new ActivityResultContracts.RequestPermission(),
            granted -> {
                if (granted) startCamera();
                else Toast.makeText(this, "Camera permission required",
                    Toast.LENGTH_LONG).show();
            }
        );

    private final androidx.activity.result.ActivityResultLauncher<String> audioPermission =
        registerForActivityResult(
            new ActivityResultContracts.RequestPermission(),
            granted -> {
                if (granted) startRecording();
                else Toast.makeText(this,
                    "Microphone permission required",
                    Toast.LENGTH_LONG).show();
            }
        );

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setBackgroundColor(Color.BLACK);

        previewView = new PreviewView(this);
        layout.addView(previewView,
            new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        Button capture = new Button(this);
        capture.setText("CAPTURE PHOTO");


        layout.addView(capture);

        zoomLabel = new TextView(this);
        zoomLabel.setText("ZOOM: 1.0x");
        zoomLabel.setTextColor(Color.WHITE);
        layout.addView(zoomLabel);

        zoomSlider = new SeekBar(this);
        zoomSlider.setMax(100);
        layout.addView(zoomSlider);

        videoButton = new Button(this);
        videoButton.setText("START VIDEO");
        layout.addView(videoButton);

        setContentView(layout);

        capture.setOnClickListener(v -> takePhoto());
        videoButton.setOnClickListener(v -> toggleRecording());
        zoomSlider.setOnSeekBarChangeListener(
            new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(
                    SeekBar seekBar, int progress, boolean fromUser) {
                    if (camera == null) return;

                    var state = camera.getCameraInfo().getZoomState().getValue();
                    if (state == null) return;

                    float min = state.getMinZoomRatio();
                    float max = state.getMaxZoomRatio();
                    float ratio = min + (max - min) * progress / 100f;

                    camera.getCameraControl().setZoomRatio(ratio);
                    zoomLabel.setText(String.format(
                        java.util.Locale.US, "ZOOM: %.1fx", ratio));
                }

                @Override
                public void onStartTrackingTouch(SeekBar seekBar) {}

                @Override
                public void onStopTrackingTouch(SeekBar seekBar) {}
            }
        );


        if (ContextCompat.checkSelfPermission(this,
                Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) {
            startCamera();
        } else {
            permission.launch(Manifest.permission.CAMERA);
        }
    }

    private void startCamera() {
        var future = ProcessCameraProvider.getInstance(this);

        future.addListener(() -> {
            try {
                ProcessCameraProvider provider = future.get();

                Preview preview = new Preview.Builder().build();
                preview.setSurfaceProvider(
                    previewView.getSurfaceProvider());

                imageCapture = new ImageCapture.Builder()
                    .setCaptureMode(
                        ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .build();

                Recorder recorder = new Recorder.Builder()
                    .setQualitySelector(
                        QualitySelector.from(Quality.FHD))
                    .build();

                videoCapture = VideoCapture.withOutput(recorder);

                provider.unbindAll();
                camera = provider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    imageCapture,
                    videoCapture
                );

            } catch (Exception e) {
                Toast.makeText(this,
                    "Camera error: " + e.getMessage(),
                    Toast.LENGTH_LONG).show();
            }
        }, ContextCompat.getMainExecutor(this));
    }

    private void toggleRecording() {
        if (isRecording) {
            stopRecording();
            return;
        }

        if (ContextCompat.checkSelfPermission(
                this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            audioPermission.launch(Manifest.permission.RECORD_AUDIO);
            return;
        }

        startRecording();
    }


    private void startRecording() {
        if (videoCapture == null) {
            Toast.makeText(this, "Camera not ready", Toast.LENGTH_SHORT).show();
            return;
        }

        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME,
                "PK_Video_" + System.currentTimeMillis() + ".mp4");
        values.put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4");
        values.put(MediaStore.Video.Media.RELATIVE_PATH,
                "Movies/PKCameraPro");

        MediaStoreOutputOptions options =
                new MediaStoreOutputOptions.Builder(
                        getContentResolver(),
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
                        .setContentValues(values)
                        .build();

        PendingRecording pending = videoCapture.getOutput()
                .prepareRecording(this, options)
                .withAudioEnabled();

        activeRecording = pending.start(
                ContextCompat.getMainExecutor(this),
                event -> {
                    if (event instanceof VideoRecordEvent.Start) {
                        isRecording = true;
                        videoButton.setText("STOP VIDEO");
                        Toast.makeText(this,
                                "Recording started", Toast.LENGTH_SHORT).show();

                    } else if (event instanceof VideoRecordEvent.Finalize) {
                        VideoRecordEvent.Finalize result =
                                (VideoRecordEvent.Finalize) event;

                        isRecording = false;
                        activeRecording = null;
                        videoButton.setText("START VIDEO");

                        if (!result.hasError()) {
                            Toast.makeText(this,
                                    "Video saved: Movies/PKCameraPro",
                                    Toast.LENGTH_LONG).show();
                        } else {
                            Toast.makeText(this,
                                    "Recording error: " + result.getError(),
                                    Toast.LENGTH_LONG).show();
                        }
                    }
                });
    }

    private void stopRecording() {
        if (activeRecording != null) {
            activeRecording.stop();
        }
    }

    private void takePhoto() {
        if (imageCapture == null) return;

        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME,
            "PK_" + System.currentTimeMillis() + ".jpg");
        values.put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg");
        values.put(MediaStore.Images.Media.RELATIVE_PATH,
            "Pictures/PKCameraPro");

        ImageCapture.OutputFileOptions options =
            new ImageCapture.OutputFileOptions.Builder(
                getContentResolver(),
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                values
            ).build();

        imageCapture.takePicture(
            options,
            ContextCompat.getMainExecutor(this),
            new ImageCapture.OnImageSavedCallback() {
                @Override
                public void onImageSaved(
                    ImageCapture.OutputFileResults result) {

                    lastPhotoUri = result.getSavedUri();
                    if (lastPhotoUri != null) {
                        Toast.makeText(MainActivity.this,
                            "Photo Saved! Processing...",
                            Toast.LENGTH_SHORT).show();
                        enhanceLastPhoto();
                    }
                }

                @Override
                public void onError(ImageCaptureException error) {
                    Toast.makeText(MainActivity.this,
                        "Photo Error: " + error.getMessage(),
                        Toast.LENGTH_LONG).show();
                }
            }
        );
    }

    private void enhanceLastPhoto() {
        if (lastPhotoUri == null) return;

        Uri photoUri = lastPhotoUri;

        executor.execute(() -> {
            Bitmap original = null;
            Bitmap enhanced = null;

            try {
                original = loadBitmap(photoUri);

                InputImage inputImage =
                    InputImage.fromBitmap(original, 0);

                SegmentationMask mask = Tasks.await(
                    segmenter.process(inputImage));

                enhanced = applyPortraitBlur(original, mask);

                Bitmap clearPhoto = enhanceBitmap(enhanced);
                enhanced.recycle();
                enhanced = clearPhoto;

                Uri savedUri = saveEnhancedPhoto(enhanced);

                runOnUiThread(() ->
                    Toast.makeText(MainActivity.this,
                        "Enhanced Photo Saved!",
                        Toast.LENGTH_LONG).show());

            } catch (Exception e) {
                runOnUiThread(() ->
                    Toast.makeText(MainActivity.this,
                        "Enhance Error: " + e.getMessage(),
                        Toast.LENGTH_LONG).show());

            } finally {
                if (enhanced != null && !enhanced.isRecycled()) {
                    enhanced.recycle();
                }

                if (original != null && !original.isRecycled()) {
                    original.recycle();
                }
            }
        });
    }

    private Bitmap loadBitmap(Uri uri) throws IOException {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;

        try (InputStream in = getContentResolver()
                .openInputStream(uri)) {
            BitmapFactory.decodeStream(in, null, bounds);
        }

        int sample = 1;
        while (Math.max(bounds.outWidth, bounds.outHeight)
                / sample > 2048) {
            sample *= 2;
        }

        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = sample;
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;

        try (InputStream in = getContentResolver()
                .openInputStream(uri)) {
            Bitmap bitmap = BitmapFactory.decodeStream(
                in, null, options);

            if (bitmap == null) {
                throw new IOException("Image could not be decoded");
            }

            return bitmap;
        }
    }



    private Bitmap blurSmallBitmap(Bitmap input) {
        int w = input.getWidth();
        int h = input.getHeight();

        int[] pixels = new int[w * h];
        int[] output = new int[w * h];

        input.getPixels(pixels, 0, w, 0, 0, w, h);

        // Two gentle box-blur passes.
        for (int pass = 0; pass < 1; pass++) {
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int rs = 0, gs = 0, bs = 0, count = 0;

                    for (int dy = -2; dy <= 2; dy++) {
                        for (int dx = -2; dx <= 2; dx++) {
                            int nx = Math.max(0, Math.min(w - 1, x + dx));
                            int ny = Math.max(0, Math.min(h - 1, y + dy));
                            int c = pixels[ny * w + nx];

                            rs += Color.red(c);
                            gs += Color.green(c);
                            bs += Color.blue(c);
                            count++;
                        }
                    }

                    output[y * w + x] =
                        Color.rgb(rs / count, gs / count, bs / count);
                }
            }

            int[] temp = pixels;
            pixels = output;
            output = temp;
        }

        Bitmap result = Bitmap.createBitmap(
            w, h, Bitmap.Config.ARGB_8888);
        result.setPixels(pixels, 0, w, 0, 0, w, h);

        return result;
    }

    private Bitmap applyPortraitBlur(
            Bitmap source, SegmentationMask mask) {

        int width = source.getWidth();
        int height = source.getHeight();

        // Create a softly blurred background.
        int smallWidth = Math.max(1, width / 5);
        int smallHeight = Math.max(1, height / 5);

        Bitmap small = Bitmap.createScaledBitmap(
            source, smallWidth, smallHeight, true);

        Bitmap blurredSmall = blurSmallBitmap(small);
        small.recycle();

        Bitmap blurred = Bitmap.createScaledBitmap(
            blurredSmall, width, height, true);
        blurredSmall.recycle();

        int maskWidth = mask.getWidth();
        int maskHeight = mask.getHeight();

        ByteBuffer buffer = mask.getBuffer()
            .duplicate()
            .order(ByteOrder.nativeOrder());

        Bitmap result = Bitmap.createBitmap(
            width, height, Bitmap.Config.ARGB_8888);

        int[] originalRow = new int[width];
        int[] blurredRow = new int[width];
        int[] outputRow = new int[width];

        for (int y = 0; y < height; y++) {

            source.getPixels(
                originalRow, 0, width, 0, y, width, 1);

            blurred.getPixels(
                blurredRow, 0, width, 0, y, width, 1);

            int maskY = Math.min(
                maskHeight - 1,
                (int) ((long) y * maskHeight / height));

            for (int x = 0; x < width; x++) {

                int maskX = Math.min(
                    maskWidth - 1,
                    (int) ((long) x * maskWidth / width));

                int maskIndex = maskY * maskWidth + maskX;

                float confidence = buffer.getFloat(maskIndex * 4);

                // Smooth transition around the person edges.
                float t = Math.max(0f,
                    Math.min(1f, (confidence - 0.20f) / 0.60f));

                t = t * t * (3f - 2f * t);

                int foreground = originalRow[x];
                int background = blurredRow[x];

                int r = Math.round(
                    Color.red(foreground) * t
                    + Color.red(background) * (1f - t));

                int g = Math.round(
                    Color.green(foreground) * t
                    + Color.green(background) * (1f - t));

                int b = Math.round(
                    Color.blue(foreground) * t
                    + Color.blue(background) * (1f - t));

                outputRow[x] = Color.rgb(r, g, b);
            }

            result.setPixels(
                outputRow, 0, width, 0, y, width, 1);
        }

        blurred.recycle();

        return result;
    }

    private Bitmap enhanceBitmap(Bitmap source) {
        int width = source.getWidth();
        int height = source.getHeight();

        int[] pixels = new int[width * height];
        int[] output = new int[width * height];

        source.getPixels(pixels, 0, width, 0, 0, width, height);

        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {

                int index = y * width + x;
                int center = pixels[index];

                int left = pixels[y * width + Math.max(0, x - 1)];
                int right = pixels[y * width + Math.min(width - 1, x + 1)];
                int top = pixels[Math.max(0, y - 1) * width + x];
                int bottom = pixels[Math.min(height - 1, y + 1) * width + x];

                int r = enhanceChannel(
                    Color.red(center), Color.red(left),
                    Color.red(right), Color.red(top), Color.red(bottom));

                int g = enhanceChannel(
                    Color.green(center), Color.green(left),
                    Color.green(right), Color.green(top), Color.green(bottom));

                int b = enhanceChannel(
                    Color.blue(center), Color.blue(left),
                    Color.blue(right), Color.blue(top), Color.blue(bottom));

                output[index] = Color.rgb(r, g, b);
            }
        }

        Bitmap result = Bitmap.createBitmap(
            width, height, Bitmap.Config.ARGB_8888);

        result.setPixels(output, 0, width, 0, 0, width, height);

        return result;
    }

    private int enhanceChannel(int center, int left,
            int right, int top, int bottom) {

        float average = (left + right + top + bottom) / 4f;

        float sharp = center + (center - average) * 0.12f;
        float contrast = (sharp - 128f) * 1.04f + 128f;

        return Math.max(0, Math.min(255, Math.round(contrast)));
    }

    private Uri saveEnhancedPhoto(Bitmap bitmap) throws IOException {

        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME,
            "PK_Enhanced_" + System.currentTimeMillis() + ".jpg");
        values.put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg");
        values.put(MediaStore.Images.Media.RELATIVE_PATH,
            "Pictures/PKCameraPro/Enhanced");

        Uri uri = getContentResolver().insert(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            values);

        if (uri == null) {
            throw new IOException("MediaStore insert failed");
        }

        try (OutputStream out =
                getContentResolver().openOutputStream(uri)) {

            if (out == null || !bitmap.compress(
                    Bitmap.CompressFormat.JPEG, 95, out)) {
                throw new IOException("Image compression failed");
            }

        } catch (IOException e) {
            getContentResolver().delete(uri, null, null);
            throw e;
        }

        return uri;
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        executor.execute(() -> segmenter.close());
        executor.shutdown();
    }
}
