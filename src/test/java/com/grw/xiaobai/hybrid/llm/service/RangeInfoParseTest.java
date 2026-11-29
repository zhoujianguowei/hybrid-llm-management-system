package com.grw.xiaobai.hybrid.llm.service;

import org.junit.Assert;
import org.junit.jupiter.api.Test;

class RangeInfoParseTest {

	private static final long SIZE = 1000;

	private void assertValid(String header, long start, long end) {
		FileManagerService.RangeInfo info = FileManagerService.RangeInfo.parse(header, SIZE);
		Assert.assertTrue("should be valid: " + header, info.isValid());
		Assert.assertEquals("start of " + header, start, info.getStart());
		Assert.assertEquals("end of " + header, end, info.getEnd());
		Assert.assertEquals("contentLength of " + header, end - start + 1, info.getContentLength());
	}

	private void assertInvalid(String header) {
		FileManagerService.RangeInfo info = FileManagerService.RangeInfo.parse(header, SIZE);
		Assert.assertFalse("should be invalid: " + header, info.isValid());
	}

	@Test
	void noRangeOrUnknownUnitIsFullContent() {
		FileManagerService.RangeInfo info = FileManagerService.RangeInfo.parse(null, SIZE);
		Assert.assertTrue(info.isValid());
		Assert.assertEquals(0, info.getStart());
		Assert.assertEquals(SIZE - 1, info.getEnd());
		Assert.assertEquals(SIZE, info.getContentLength());

		info = FileManagerService.RangeInfo.parse("items=0-10", SIZE);
		Assert.assertTrue("range unit 不认识时必须整体忽略按全量处理", info.isValid());
		Assert.assertEquals(SIZE, info.getContentLength());
	}

	@Test
	void explicitAndOpenEndedRanges() {
		assertValid("bytes=0-499", 0, 499);
		assertValid("bytes=990-", 990, 999);
		assertValid("bytes=0-0", 0, 0);
	}

	@Test
	void suffixRangeMeansLastNBytes() {
		assertValid("bytes=-500", 500, 999);
		assertValid("bytes=-1", 999, 999);
		assertValid("bytes=-100000", 0, 999);
	}

	@Test
	void endIsClampedToLastByte() {
		assertValid("bytes=100-999999", 100, 999);
	}

	@Test
	void startAfterEndOrBeyondFileIsInvalid() {
		assertInvalid("bytes=500-100");
		assertInvalid("bytes=1000-");
		assertInvalid("bytes=1000-2000");
	}

	@Test
	void malformedOrMultiRangeIsInvalid() {
		assertInvalid("bytes=");
		assertInvalid("bytes=-");
		assertInvalid("bytes=-0");
		assertInvalid("bytes=-abc");
		assertInvalid("bytes=abc-");
		assertInvalid("bytes=0");
		assertInvalid("bytes=0-10,20-30");
		assertInvalid("bytes=99999999999999999999999-");
	}

	@Test
	void emptyFileAnyRangeIsInvalid() {
		Assert.assertFalse(FileManagerService.RangeInfo.parse("bytes=0-", 0).isValid());
		Assert.assertFalse(FileManagerService.RangeInfo.parse("bytes=-100", 0).isValid());
	}
}
