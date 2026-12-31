package io.github.baba983.nativedo.settings;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;

import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.Paint.ColorPickerBottomSheet;

import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

import io.github.baba983.nativedo.hooks.NativeDoHooks;

/** The paint sheet calls its colour listener on every dismissal. Only the checkmark commits here. */
final class SolidWallpaperPicker extends ColorPickerBottomSheet implements NativeDoHooks.ColorPickerHost,
        ColorPickerBottomSheet.PipetteDelegate {
    private final IntConsumer apply;

    SolidWallpaperPicker(Context context, Theme.ResourcesProvider resources, int initial, IntConsumer apply) {
        super(context, resources);
        this.apply = apply;
        setPipetteDelegate(this);
        setColor(initial | 0xff000000);
    }

    @Override
    public void bindColorControls(View done, View alpha, IntSupplier color) {
        alpha.setVisibility(View.GONE);
        done.setContentDescription("应用纯色背景");
        done.setOnClickListener(v -> {
            if (isDismissed()) return;
            int solid = color.getAsInt() | 0xff000000;
            dismiss();
            apply.accept(solid);
        });
    }

    // The sheet requires a delegate even when there is no drawing surface to sample.
    @Override public boolean isPipetteAvailable() { return false; }
    @Override public boolean isPipetteVisible() { return false; }
    @Override public void onStartColorPipette() {}
    @Override public void onStopColorPipette() {}
    @Override public View getSnapshotDrawingView() { return null; }
    @Override public void onDrawImageOverCanvas(Bitmap bitmap, Canvas canvas) {}
    @Override public void onColorSelected(int color) {}
}
