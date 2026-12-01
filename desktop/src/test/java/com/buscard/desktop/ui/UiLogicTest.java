package com.buscard.desktop.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.desktop.service.ServiceException;
import com.buscard.desktop.util.PhotoUtils;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Path;
import java.util.Random;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class UiLogicTest {

    @Test
    void axisStepsAreRoundAndCoverTheMaximum() {
        assertEquals(1, StackedBarChart.niceStep(0));
        assertEquals(250, StackedBarChart.niceStep(930));
        assertEquals(2_000_000, StackedBarChart.niceStep(6_900_000));
    }

    @Test
    void stationLinesAreParsedInOrder() {
        var s = RoutePanel.parseStations("101; A\n\n102 ; B c\n");
        assertEquals(2, s.size());
        assertEquals("B c", s.get(1).name());
        assertEquals(2, s.get(1).sequenceOrder());
        for (String bad : new String[] {"101; A", "x; A\n2; B", "1; A\n1; B", "0; A\n2; B", "101\n102"}) {
            assertThrows(ServiceException.class, () -> RoutePanel.parseStations(bad), bad);
        }
    }

    @Test
    void shortMoney() {
        assertEquals("6,9 tr", ReportPanel.shortMoney(6_900_000));
        assertEquals("560 k", ReportPanel.shortMoney(560_000));
    }

    @Test
    void photosFitBothTheCardAndTheBackend(@TempDir Path dir) throws Exception {
        BufferedImage noise = new BufferedImage(600, 800, BufferedImage.TYPE_INT_RGB);
        Random r = new Random(1);
        for (int y = 0; y < 800; y++) {
            for (int x = 0; x < 600; x++) {
                noise.setRGB(x, y, r.nextInt(0x1000000));
            }
        }
        File f = dir.resolve("noise.png").toFile();
        ImageIO.write(noise, "png", f);
        byte[] jpeg = PhotoUtils.preparePhotoForCard(f);
        assertTrue(jpeg.length <= 8192, String.valueOf(jpeg.length));
        assertTrue(PhotoUtils.bytesToImage(jpeg) != null);
    }
}
