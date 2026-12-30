package com.frameguide;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Rect;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadow.api.Shadow;

/**
 * Robolectric 4.14's default region decoder allocates a blank rectangle even in native mode.
 * For the small JPEG fixture, decode the actual file and honor the application's requested rect.
 * No camera, orientation, recovery, framing or expected chart colors are simulated here.
 */
@Implements(BitmapRegionDecoder.class)
public class PixelRegionDecoder {
    private Bitmap image;

    @Implementation
    protected static BitmapRegionDecoder newInstance(String path, boolean shareable) {
        BitmapRegionDecoder decoder = Shadow.newInstanceOf(BitmapRegionDecoder.class);
        PixelRegionDecoder shadow = Shadow.extract(decoder);
        shadow.image = BitmapFactory.decodeFile(path);
        return decoder;
    }

    @Implementation protected int getWidth() { return image.getWidth(); }
    @Implementation protected int getHeight() { return image.getHeight(); }

    @Implementation
    protected Bitmap decodeRegion(Rect area, BitmapFactory.Options options) {
        return Bitmap.createBitmap(image, area.left, area.top, area.width(), area.height());
    }

    @Implementation protected void recycle() { image.recycle(); }
}
