package com.vibestudio.app.service;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class LogViewerServiceTest {

    private LogViewerService mService;

    @Before
    public void setUp() {
        mService = LogViewerService.getInstance();
        mService.stopLogcatCapture();
        mService.clear();
    }

    @Test
    public void testLogCacheSizeCap() {
        String thousandCharLine = new String(new char[1000]).replace('\0', 'A');
        for (int i = 0; i < 20; i++) {
            mService.i("TestTag", thousandCharLine);
        }

        String allLogs = mService.getAllLogs();
        int totalBytes = allLogs.getBytes().length;

        assertTrue("Log buffer bytes (" + totalBytes + ") should be in (0, 10240]", totalBytes > 0 && totalBytes <= 10240);
    }

    @Test
    public void testClearLogs() {
        mService.i("TestTag", "Hello World");
        assertTrue(mService.getAllLogs().contains("Hello World"));

        mService.clear();
        assertEquals("", mService.getAllLogs());
    }
}
