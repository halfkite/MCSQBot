package cn.mcsqbot;

import org.junit.jupiter.api.Test;
import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class OnlineListImageTest {
    @Test void rendersReadablePngAndPagesForLargeServer() throws Exception {
        List<OnlineListImage.Player> players = new ArrayList<>();
        for (int i = 0; i < 41; i++) players.add(new OnlineListImage.Player("Player" + i, i % 2 == 0, 3_600_000));
        List<byte[]> pages = OnlineListImage.renderPages("Minecraft", players,
                OnlineListImage.Stats.from(25_000_000, 20));
        assertEquals(3, pages.size());
        for (byte[] page : pages) {
            var image = ImageIO.read(new ByteArrayInputStream(page));
            assertNotNull(image);
            assertEquals(760, image.getWidth());
            assertTrue(image.getHeight() > 200);
        }
    }

    @Test void estimatesTpsFromMsptAndCapsAtConfiguredTickRate() {
        assertEquals(20, OnlineListImage.Stats.from(25_000_000, 20).tps(), 0.001);
        assertEquals(10, OnlineListImage.Stats.from(100_000_000, 20).tps(), 0.001);
        assertEquals(100, OnlineListImage.Stats.from(100_000_000, 20).mspt(), 0.001);
    }
}
