package org.esupportail.esupdssclient.systray;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.URL;

/** Cached tray variants, adding a soft status halo along the original logo outline. */
public final class ConnectionStatusTrayIcons {

    private final BufferedImage connected;
    private final BufferedImage disconnected;

    public ConnectionStatusTrayIcons(URL source) throws IOException {
        BufferedImage logo = ImageIO.read(source);
        if (logo == null) {
            throw new IOException("Unsupported tray icon image");
        }
        connected = render(logo, new Color(57, 255, 20));
        disconnected = render(logo, new Color(160, 166, 175));
    }

    public BufferedImage getImage(boolean isConnected) {
        return isConnected ? connected : disconnected;
    }

    private static BufferedImage render(BufferedImage logo, Color color) {
        int size = 128;
        BufferedImage foreground = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = foreground.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            // Preserve as much logo detail as possible at 16–24 px tray sizes.
            double scale = 104.0 / Math.max(logo.getWidth(), logo.getHeight());
            int width = (int) Math.round(logo.getWidth() * scale);
            int height = (int) Math.round(logo.getHeight() * scale);
            graphics.drawImage(logo, (size - width) / 2, (size - height) / 2, width, height, null);
        } finally {
            graphics.dispose();
        }

        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        int radius = 16;
        int rgb = color.getRGB() & 0x00ffffff;
        // Dilate the alpha silhouette with a soft falloff, rather than enclosing
        // the logo in a separate geometric shape. The interior stays unchanged.
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                int alpha = 0;
                for (int dy = -radius; dy <= radius; dy++) {
                    for (int dx = -radius; dx <= radius; dx++) {
                        int sx = x + dx;
                        int sy = y + dy;
                        double distance = Math.sqrt(dx * dx + dy * dy);
                        if (distance > radius || sx < 0 || sx >= size || sy < 0 || sy >= size) {
                            continue;
                        }
                        double strength = distance <= 7 ? 1.0 : (radius + 1.0 - distance) / (radius - 6.0);
                        alpha = Math.max(alpha, (int) ((foreground.getRGB(sx, sy) >>> 24) * strength));
                    }
                }
                image.setRGB(x, y, (alpha << 24) | rgb);
            }
        }
        graphics = image.createGraphics();
        try {
            graphics.drawImage(foreground, 0, 0, null);
        } finally {
            graphics.dispose();
        }
        return image;
    }
}
