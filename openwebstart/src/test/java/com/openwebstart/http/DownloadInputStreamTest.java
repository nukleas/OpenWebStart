package com.openwebstart.http;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

class DownloadInputStreamTest {

    private static final int DATA_SIZE = 100_000;

    @Test
    void readIntoBufferReturnsContent() throws Exception {
        //given
        final byte[] rawData = createData();
        final DownloadInputStream inputStream = new DownloadInputStream(new ByteArrayInputStream(rawData), rawData.length, createUrl());

        //when
        final byte[] result = readWithBuffer(inputStream);

        //than
        Assertions.assertArrayEquals(rawData, result);
        Assertions.assertEquals(rawData.length, inputStream.getDownloaded());
    }

    @Test
    void readIntoBufferDoesNotReadSingleBytes() throws Exception {
        //given
        final byte[] rawData = createData();
        final AtomicInteger singleByteReads = new AtomicInteger();
        final InputStream rawInputStream = new ByteArrayInputStream(rawData) {
            @Override
            public synchronized int read() {
                singleByteReads.incrementAndGet();
                return super.read();
            }
        };
        final DownloadInputStream inputStream = new DownloadInputStream(rawInputStream, rawData.length, createUrl());

        //when
        readWithBuffer(inputStream);

        //than
        Assertions.assertEquals(0, singleByteReads.get());
    }

    @Test
    void readIntoBufferCalculatesHash() throws Exception {
        //given
        final byte[] rawData = createData();
        final String expectedHash = ConnectionUtils.toHex(MessageDigest.getInstance("SHA-256").digest(rawData));
        final DownloadInputStream inputStream = new DownloadInputStream(new ByteArrayInputStream(rawData), rawData.length, createUrl());

        //when
        readWithBuffer(inputStream);

        //than
        Assertions.assertEquals(expectedHash, inputStream.getHash().get());
    }

    @Test
    void readIntoBufferNotifiesListeners() throws Exception {
        //given
        final byte[] rawData = createData();
        final List<Double> percentages = new ArrayList<>();
        final AtomicLong doneSize = new AtomicLong(-1);
        final DownloadInputStream inputStream = new DownloadInputStream(new ByteArrayInputStream(rawData), rawData.length, createUrl());
        inputStream.addDownloadPercentageListener(percentages::add);
        inputStream.addDownloadDoneListener(doneSize::set);

        //when
        readWithBuffer(inputStream);

        //than
        Assertions.assertFalse(percentages.isEmpty());
        Assertions.assertEquals(1.0d, percentages.get(percentages.size() - 1), 0.000001d);
        Assertions.assertEquals(rawData.length, doneSize.get());
    }

    @Test
    void readSingleBytesAndReadIntoBufferCalculateSameHash() throws Exception {
        //given
        final byte[] rawData = createData();
        final DownloadInputStream singleByteStream = new DownloadInputStream(new ByteArrayInputStream(rawData), rawData.length, createUrl());
        final DownloadInputStream bufferStream = new DownloadInputStream(new ByteArrayInputStream(rawData), rawData.length, createUrl());

        //when
        while (singleByteStream.read() >= 0) {
            // read everything
        }
        singleByteStream.close();
        readWithBuffer(bufferStream);

        //than
        Assertions.assertEquals(singleByteStream.getDownloaded(), bufferStream.getDownloaded());
        Assertions.assertEquals(singleByteStream.getHash().get(), bufferStream.getHash().get());
    }

    private static byte[] readWithBuffer(final InputStream inputStream) throws IOException {
        final ByteArrayOutputStream result = new ByteArrayOutputStream();
        final byte[] buffer = new byte[8192];
        int count;
        while ((count = inputStream.read(buffer, 0, buffer.length)) >= 0) {
            result.write(buffer, 0, count);
        }
        return result.toByteArray();
    }

    private static byte[] createData() {
        final byte[] rawData = new byte[DATA_SIZE];
        new Random(42).nextBytes(rawData);
        return rawData;
    }

    private static URL createUrl() throws IOException {
        return new URL("http://localhost/download");
    }
}
