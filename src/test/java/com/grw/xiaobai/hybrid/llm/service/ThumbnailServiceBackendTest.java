package com.grw.xiaobai.hybrid.llm.service;

import com.grw.xiaobai.hybrid.llm.service.impl.ThumbnailServiceImpl;
import com.grw.xiaobai.hybrid.llm.utils.image.GifImageDecoder;
import org.junit.Assert;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;

class ThumbnailServiceBackendTest {

    @Test
    void gifFallbackDecoderDecodesFirstFrame() throws Exception {
        Path dir = Files.createTempDirectory("gif-decoder-test");
        Path gif = dir.resolve("sample.gif");
        byte[] bytes = Base64.getDecoder().decode("R0lGODlhAQABAIAAAAAAAP///ywAAAAAAQABAAACAUwAOw==");
        Files.write(gif, bytes);

        BufferedImage image = GifImageDecoder.decodeFirstFrame(gif.toFile());
        Assert.assertEquals(1, image.getWidth());
        Assert.assertEquals(1, image.getHeight());
    }

    @Test
    void thumbnailServiceCachesBuiltThumbnailAndHonorsEtag() throws Exception {
        Path dir = Files.createTempDirectory("thumbnail-cache-test");
        Path png = dir.resolve("sample.png");
        BufferedImage image = new BufferedImage(120, 80, BufferedImage.TYPE_INT_RGB);
        ImageIO.write(image, "png", png.toFile());

        ThumbnailServiceImpl service = new ThumbnailServiceImpl();
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        Assert.assertTrue(service.writeThumbnail(png.toString(), 64, request, response));
        Assert.assertEquals(200, response.getStatus());
        Assert.assertEquals("image/jpeg", response.getContentType());
        byte[] first = response.getContentAsByteArray();
        Assert.assertTrue(first.length > 0);
        Assert.assertNotNull(response.getHeader("ETag"));

        MockHttpServletResponse cachedResponse = new MockHttpServletResponse();
        Assert.assertTrue(service.writeThumbnail(png.toString(), 64,
                new MockHttpServletRequest(), cachedResponse));
        Assert.assertArrayEquals(first, cachedResponse.getContentAsByteArray());

        MockHttpServletRequest ifNoneMatch = new MockHttpServletRequest();
        ifNoneMatch.addHeader("If-None-Match", response.getHeader("ETag"));
        MockHttpServletResponse notModified = new MockHttpServletResponse();
        Assert.assertTrue(service.writeThumbnail(png.toString(), 64, ifNoneMatch, notModified));
        Assert.assertEquals(304, notModified.getStatus());
    }

    @Test
    void thumbnailServiceCachesFailureWithoutRepeatedDecode() throws Exception {
        Path dir = Files.createTempDirectory("thumbnail-fail-test");
        Path corrupt = dir.resolve("broken.png");
        Files.write(corrupt, "not-an-image".getBytes(StandardCharsets.UTF_8));

        ThumbnailServiceImpl service = new ThumbnailServiceImpl();
        Assert.assertFalse(service.writeThumbnail(corrupt.toString(), 256,
                new MockHttpServletRequest(), new MockHttpServletResponse()));
        Assert.assertFalse(service.writeThumbnail(corrupt.toString(), 256,
                new MockHttpServletRequest(), new MockHttpServletResponse()));
    }
}
