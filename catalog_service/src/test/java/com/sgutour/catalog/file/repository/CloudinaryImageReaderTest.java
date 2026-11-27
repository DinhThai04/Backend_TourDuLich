package com.sgutour.catalog.file.repository;

import com.sgutour.catalog.common.util.ImageUploadPolicy;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CloudinaryImageReaderTest {

    @Test
    void allowsOnlyHttpsUrlsUnderConfiguredCloudinaryAccount() {
        URI valid = CloudinaryImageReader.validateUrl(
                "https://res.cloudinary.com/demo-cloud/image/upload/v1/tour.webp",
                "demo-cloud");
        assertEquals("res.cloudinary.com", valid.getHost());

        for (String bad : new String[]{
                "http://res.cloudinary.com/demo-cloud/image/upload/v1/tour.webp",
                "https://evil.example/demo-cloud/image/upload/v1/tour.webp",
                "https://res.cloudinary.com/other-cloud/image/upload/v1/tour.webp",
                "https://res.cloudinary.com/demo-cloud/image/upload/../other/tour.webp",
                "https://res.cloudinary.com/demo-cloud/image/upload/v1/tour.webp?x=1"
        }) {
            assertThrows(IllegalArgumentException.class, () -> CloudinaryImageReader.validateUrl(bad, "demo-cloud"));
        }
    }

    @Test
    void readsBoundedValidImageResponseAndRejectsOversize() throws Exception {
        byte[] payload = new byte[]{1, 2, 3, 4};
        HttpURLConnection conn = mock(HttpURLConnection.class);
        when(conn.getResponseCode()).thenReturn(200);
        when(conn.getContentType()).thenReturn("image/webp");
        when(conn.getContentLengthLong()).thenReturn((long) payload.length);
        when(conn.getInputStream()).thenReturn(new ByteArrayInputStream(payload));

        var reader = new CloudinaryImageReader() {
            @Override
            protected HttpURLConnection open(URI uri) {
                return conn;
            }
        };
        assertArrayEquals(payload, reader.read(
                "https://res.cloudinary.com/demo-cloud/image/upload/v1/tour.webp", "demo-cloud"));

        assertThrows(IOException.class, () ->
                CloudinaryImageReader.readBounded(new ByteArrayInputStream(new byte[(int) ImageUploadPolicy.MAX_BYTES + 1])));
    }
}
