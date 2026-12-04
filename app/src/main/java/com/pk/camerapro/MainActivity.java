
package com.pk.camerapro;

import android.Manifest;
import android.content.ContentValues;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Toast;

import androidx.activity.ComponentActivity;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageCapture;
import androidx.camera.core.ImageCaptureException;
import androidx.camera.core.Preview;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.core.content.ContextCompat;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.segmentation.Segmentation;
import com.google.mlkit.vision.segmentation.SegmentationMask;
import com.google.mlkit.vision.segmentation.Segmenter;
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions;

import java.io.InputStream;
import java.io.OutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends ComponentActivity {

    private PreviewView previewView;
    private ImageCapture imageCapture;
    private Uri lastPhotoUri;
    private Button enhanceButton;

    private final ExecutorService executor =
            Executors.newSingleThreadExecutor();

    private final androidx.activity.result.ActivityResultLauncher<String> permission =
            registerForActivityResult(
                    new ActivityResultContracts.RequestPermission(),
                    granted -> {
                        if (granted) startCamera();
                        else Toast.makeText(this,
                                "Camera permission required",
                                Toast.LENGTH_LONG).show();
                    });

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

        enhanceButton = new Button(this);
        enhanceButton.setText("DSLR BLUR 80%");
        enhanceButton.setEnabled(false);

        layout.addView(capture);
        layout.addView(enhanceButton);

        setContentView(layout);

        capture.setOnClickListener(v -> takePhoto());
        enhanceButton.setOnClickListener(v -> enhanceLastPhoto());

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

                provider.unbindAll();
                provider.bindToLifecycle(
                        this,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        preview,
                        imageCapture);

            } catch (Exception e) {
                Toast.makeText(this,
                        "Camera error: " + e.getMessage(),
                        Toast.LENGTH_LONG).show();
            }
        }, ContextCompat.getMainExecutor(this));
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
                        values).build();

        imageCapture.takePicture(
                options,
                ContextCompat.getMainExecutor(this),
                new ImageCapture.OnImageSavedCallback() {
                    @Override
                    public void onImageSaved(
                            ImageCapture.OutputFileResults result) {
                        lastPhotoUri = result.getSavedUri();
                        enhanceButton.setEnabled(lastPhotoUri != null);

                        Toast.makeText(MainActivity.this,
                                "Photo Saved Successfully!",
                                Toast.LENGTH_SHORT).show();
                    }

                    @Override
                    public void onError(ImageCaptureException error) {
                        Toast.makeText(MainActivity.this,
                                "Photo Error: " + error.getMessage(),
                                Toast.LENGTH_LONG).show();
                    }
                });
    }

    private void enhanceLastPhoto() {
        if (lastPhotoUri == null) return;

        enhanceButton.setEnabled(false);
        enhanceButton.setText("AI DSLR PROCESSING...");

        Uri photoUri = lastPhotoUri;

        executor.execute(() -> {
            Bitmap original = null;
            Bitmap enhanced = null;
            Bitmap portrait = null;

            try {
                original = loadBitmap(photoUri);
                enhanced = enhanceBitmap(original);
                original.recycle();
                original = null;

                portrait = applyPortraitBlur(enhanced);

                enhanced.recycle();
                enhanced = null;

                Uri savedUri = saveEnhancedPhoto(portrait);

                runOnUiThread(() -> {
                    enhanceButton.setEnabled(true);
                    enhanceButton.setText("DSLR BLUR 80%");

                    Toast.makeText(MainActivity.this,
                            savedUri != null
                                    ? "AI DSLR Photo Saved!"
                                    : "Could not save photo",
                            Toast.LENGTH_LONG).show();
                });

            } catch (Exception e) {
                runOnUiThread(() -> {
                    enhanceButton.setEnabled(true);
                    enhanceButton.setText("DSLR BLUR 80%");
                    Toast.makeText(MainActivity.this,
                            "Blur Error: " + e.getMessage(),
                            Toast.LENGTH_LONG).show();
                });
            } finally {
                if (original != null) original.recycle();
                if (enhanced != null) enhanced.recycle();
                if (portrait != null) portrait.recycle();
            }
        });
    }

    private Bitmap applyPortraitBlur(Bitmap source) throws Exception {

        SelfieSegmenterOptions options =
                new SelfieSegmenterOptions.Builder()
                        .setDetectorMode(
                                SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
                        .build();

        Segmenter segmenter = Segmentation.getClient(options);

        try {
            InputImage input = InputImage.fromBitmap(source, 0);
            SegmentationMask mask =
                    Tasks.await(segmenter.process(input));

            Bitmap blurred = createStrongBlur(source);

            int width = source.getWidth();
            int height = source.getHeight();

            int[] foreground = new int[width * height];
            int[] background = new int[width * height];
            int[] output = new int[width * height];

            source.getPixels(foreground, 0, width,
                    0, 0, width, height);

            blurred.getPixels(background, 0, width,
                    0, 0, width, height);

            blurred.recycle();

            ByteBuffer buffer = mask.getBuffer();
            buffer.rewind();
            buffer.order(ByteOrder.nativeOrder());

            int maskWidth = mask.getWidth();
            int maskHeight = mask.getHeight();

            for (int y = 0; y < height; y++) {
                int my = Math.min(maskHeight - 1,
                        y * maskHeight / height);

                for (int x = 0; x < width; x++) {
                    int mx = Math.min(maskWidth - 1,
                            x * maskWidth / width);

                    int maskIndex = my * maskWidth + mx;
                    float confidence =
                            buffer.getFloat(maskIndex * 4);

                    // Soft edges for natural subject separation
                    float alpha = smoothStep(
                            0.35f, 0.65f, confidence);

                    int index = y * width + x;

                    int fg = foreground[index];
                    int bg = background[index];

                    int r = blend(Color.red(bg),
                            Color.red(fg), alpha);
                    int g = blend(Color.green(bg),
                            Color.green(fg), alpha);
                    int b = blend(Color.blue(bg),
                            Color.blue(fg), alpha);

                    output[index] = Color.rgb(r, g, b);
                }
            }

            Bitmap result = Bitmap.createBitmap(
                    width, height, Bitmap.Config.ARGB_8888);

            result.setPixels(output, 0, width,
                    0, 0, width, height);

            return result;

        } finally {
            segmenter.close();
        }
    }

    private float smoothStep(float edge0,
                             float edge1, float value) {
        float t = Math.max(0f, Math.min(1f,
                (value - edge0) / (edge1 - edge0)));
        return t * t * (3f - 2f * t);
    }

    private int blend(int background,
                      int foreground, float alpha) {
        return Math.max(0, Math.min(255,
                Math.round(background * (1f - alpha)
                        + foreground * alpha)));
    }

    private Bitmap createStrongBlur(Bitmap source) {

        int width = source.getWidth();
        int height = source.getHeight();

        int smallWidth = Math.max(1,
                Math.min(512, width / 4));
        int smallHeight = Math.max(1,
                Math.min(512, height / 4));

        Bitmap small = Bitmap.createScaledBitmap(
                source, smallWidth, smallHeight, true);

        int count = smallWidth * smallHeight;

        int[] pixels = new int[count];
        int[] temp = new int[count];

        small.getPixels(pixels, 0, smallWidth,
                0, 0, smallWidth, smallHeight);

        int radius = 10;

        // Horizontal blur
        for (int y = 0; y < smallHeight; y++) {
            for (int x = 0; x < smallWidth; x++) {
                int sr = 0, sg = 0, sb = 0, n = 0;

                for (int k = -radius; k <= radius; k++) {
                    int xx = Math.max(0,
                            Math.min(smallWidth - 1, x + k));
                    int c = pixels[y * smallWidth + xx];

                    sr += Color.red(c);
                    sg += Color.green(c);
                    sb += Color.blue(c);
                    n++;
                }

                temp[y * smallWidth + x] =
                        Color.rgb(sr / n, sg / n, sb / n);
            }
        }

        // Vertical blur
        for (int y = 0; y < smallHeight; y++) {
            for (int x = 0; x < smallWidth; x++) {
                int sr = 0, sg = 0, sb = 0, n = 0;

                for (int k = -radius; k <= radius; k++) {
                    int yy = Math.max(0,
                            Math.min(smallHeight - 1, y + k));
                    int c = temp[yy * smallWidth + x];

                    sr += Color.red(c);
                    sg += Color.green(c);
                    sb += Color.blue(c);
                    n++;
                }

                pixels[y * smallWidth + x] =
                        Color.rgb(sr / n, sg / n, sb / n);
            }
        }

        small.setPixels(pixels, 0, smallWidth,
                0, 0, smallWidth, smallHeight);

        Bitmap result = Bitmap.createScaledBitmap(
                small, width, height, true);

        small.recycle();
        return result;
    }

    private Bitmap loadBitmap(Uri uri) throws IOException {
        BitmapFactory.Options bounds =
                new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;

        try (InputStream in =
                     getContentResolver().openInputStream(uri)) {
            BitmapFactory.decodeStream(in, null, bounds);
        }

        int sample = 1;
        while (Math.max(bounds.outWidth, bounds.outHeight)
                / sample > 1600) {
            sample *= 2;
        }

        BitmapFactory.Options options =
                new BitmapFactory.Options();
        options.inSampleSize = sample;
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;

        try (InputStream in =
                     getContentResolver().openInputStream(uri)) {
            Bitmap bitmap = BitmapFactory.decodeStream(
                    in, null, options);

            if (bitmap == null) {
                throw new IOException(
                        "Image could not be decoded");
            }

            return bitmap;
        }
    }

    private Bitmap enhanceBitmap(Bitmap source) {
        int width = source.getWidth();
        int height = source.getHeight();

        int[] pixels = new int[width * height];
        int[] output = new int[width * height];

        source.getPixels(pixels, 0, width,
                0, 0, width, height);

        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {

                int index = y * width + x;
                int center = pixels[index];

                int left = pixels[y * width
                        + Math.max(0, x - 1)];
                int right = pixels[y * width
                        + Math.min(width - 1, x + 1)];
                int top = pixels[Math.max(0, y - 1)
                        * width + x];
                int bottom = pixels[Math.min(height - 1, y + 1)
                        * width + x];

                int r = enhanceChannel(Color.red(center),
                        Color.red(left), Color.red(right),
                        Color.red(top), Color.red(bottom));

                int g = enhanceChannel(Color.green(center),
                        Color.green(left), Color.green(right),
                        Color.green(top), Color.green(bottom));

                int b = enhanceChannel(Color.blue(center),
                        Color.blue(left), Color.blue(right),
                        Color.blue(top), Color.blue(bottom));

                output[index] = Color.rgb(r, g, b);
            }
        }

        Bitmap result = Bitmap.createBitmap(
                width, height, Bitmap.Config.ARGB_8888);

        result.setPixels(output, 0, width,
                0, 0, width, height);

        return result;
    }

    private int enhanceChannel(int center, int left,
                               int right, int top, int bottom) {

        float average = (left + right + top + bottom) / 4f;

        float sharp = center + (center - average) * 0.30f;
        float contrast = (sharp - 128f) * 1.12f + 131f;

        return Math.max(0,
                Math.min(255, Math.round(contrast)));
    }

    private Uri saveEnhancedPhoto(Bitmap bitmap)
            throws IOException {

        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME,
                "PK_DSLR_" + System.currentTimeMillis() + ".jpg");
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
                throw new IOException(
                        "Image compression failed");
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
        executor.shutdown();
    }
}
