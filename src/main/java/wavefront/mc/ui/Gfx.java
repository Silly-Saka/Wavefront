package wavefront.mc.ui;

import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;

/**
 * The handful of 2D drawing calls the settings screen needs. The game renamed them between
 * versions, so they are wrapped here and the screen itself reads the same for every version.
 */
final class Gfx {
    //? if >=26.1 {
    private final net.minecraft.client.gui.GuiGraphicsExtractor g;

    Gfx(net.minecraft.client.gui.GuiGraphicsExtractor g) {
        this.g = g;
    }
    //?} else {
    /*private final net.minecraft.client.gui.GuiGraphics g;

    Gfx(net.minecraft.client.gui.GuiGraphics g) {
        this.g = g;
    }
    *///?}

    void fill(int x1, int y1, int x2, int y2, int colour) {
        g.fill(x1, y1, x2, y2, colour);
    }

    /** A one-pixel frame. */
    void outline(int x, int y, int w, int h, int colour) {
        //? if >=26.1 {
        g.outline(x, y, w, h, colour);
        //?} else {
        /*g.fill(x, y, x + w, y + 1, colour);
        g.fill(x, y + h - 1, x + w, y + h, colour);
        g.fill(x, y + 1, x + 1, y + h - 1, colour);
        g.fill(x + w - 1, y + 1, x + w, y + h - 1, colour);
        *///?}
    }

    void text(Font font, Component text, int x, int y, int colour, boolean shadow) {
        //? if >=26.1 {
        g.text(font, text, x, y, colour, shadow);
        //?} else {
        /*g.drawString(font, text, x, y, colour, shadow);
        *///?}
    }

    void text(Font font, String text, int x, int y, int colour, boolean shadow) {
        //? if >=26.1 {
        g.text(font, text, x, y, colour, shadow);
        //?} else {
        /*g.drawString(font, text, x, y, colour, shadow);
        *///?}
    }

    /** Text broken over several lines to fit a width. */
    void wrapped(Font font, Component text, int x, int y, int width, int colour) {
        //? if >=26.1 {
        g.textWithWordWrap(font, text, x, y, width, colour);
        //?} else {
        /*g.drawWordWrap(font, text, x, y, width, colour);
        *///?}
    }

    /** Only draws inside this box until {@link #clipOff}. */
    void clip(int x1, int y1, int x2, int y2) {
        g.enableScissor(x1, y1, x2, y2);
    }

    void clipOff() {
        g.disableScissor();
    }
}
