package com.grw.xiaobai.hybrid.llm.service;

import com.grw.xiaobai.hybrid.llm.entity.file.FileOperationProgress;
import com.grw.xiaobai.hybrid.llm.entity.file.FileOperationRequest;
import com.grw.xiaobai.hybrid.llm.entity.file.FileOperationResponse;
import com.grw.xiaobai.hybrid.llm.entity.file.LockResult;
import com.grw.xiaobai.hybrid.llm.entity.file.TreeStats;
import com.grw.xiaobai.hybrid.llm.enums.FileOperationEnum;
import com.grw.xiaobai.hybrid.llm.enums.FileOperationStatus;
import com.grw.xiaobai.hybrid.llm.enums.LockFailReason;
import com.grw.xiaobai.hybrid.llm.service.impl.CoreFileOperationServiceImpl;
import com.grw.xiaobai.hybrid.llm.service.impl.FileLockServiceImpl;
import com.grw.xiaobai.hybrid.llm.utils.FileOperationUtils;
import org.junit.Assert;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import javax.validation.ConstraintViolation;
import javax.validation.Validation;

class FileOperationBackendTest {

    private FileOperationRequest request(String opId, FileOperationEnum op, String target, String... paths) {
        FileOperationRequest r = new FileOperationRequest();
        r.setOperationId(opId);
        r.setOperation(op);
        r.setTargetPath(target);
        r.setPathList(new ArrayList<>(Arrays.asList(paths)));
        return r;
    }

    @Test
    void lockDifferentFilesInSameDirectoryDoNotConflict() throws Exception {
        Path dir = Files.createTempDirectory("file-lock-test");
        Path a = dir.resolve("a.txt");
        Path b = dir.resolve("b.txt");
        Files.write(a, "a".getBytes(StandardCharsets.UTF_8));
        Files.write(b, "b".getBytes(StandardCharsets.UTF_8));
        FileLockServiceImpl lockService = newLockService(true);

        LockResult r1 = lockService.acquire(request("op1", FileOperationEnum.COPY, null, a.toString()));
        LockResult r2 = lockService.acquire(request("op2", FileOperationEnum.COPY, null, b.toString()));
        Assert.assertTrue(r1.isSuccess());
        Assert.assertTrue(r2.isSuccess());

        // same file shared read allowed
        LockResult r3 = lockService.acquire(request("op3", FileOperationEnum.COPY, null, a.toString()));
        Assert.assertTrue(r3.isSuccess());

        // write on same file conflicts with read
        LockResult r4 = lockService.acquire(request("op4", FileOperationEnum.MOVE, dir.toString(), a.toString()));
        Assert.assertFalse(r4.isSuccess());
        Assert.assertTrue(r4.getFailReasons().contains(LockFailReason.FILE_READ_LOCKED));

        lockService.release(request("op1", FileOperationEnum.COPY, null, a.toString()));
        LockResult r5 = lockService.acquire(request("op5", FileOperationEnum.MOVE, dir.toString(), a.toString()));
        Assert.assertFalse(r5.isSuccess());

        lockService.release(request("op3", FileOperationEnum.COPY, null, a.toString()));
        LockResult r6 = lockService.acquire(request("op6", FileOperationEnum.MOVE, dir.toString(), a.toString()));
        Assert.assertTrue(r6.isSuccess());
        lockService.release(request("op6", FileOperationEnum.MOVE, dir.toString(), a.toString()));
        lockService.release(request("op2", FileOperationEnum.COPY, null, b.toString()));
    }

    @Test
    void directoryRecursiveLockConflictsWithChildButNotSiblingDirectory() throws Exception {
        Path root = Files.createTempDirectory("file-lock-dir-test");
        Path dir = Files.createDirectory(root.resolve("parent"));
        Path child = dir.resolve("child.txt");
        Path siblingDir = Files.createDirectory(root.resolve("sibling"));
        Path siblingFile = siblingDir.resolve("other.txt");
        Files.write(child, "child".getBytes(StandardCharsets.UTF_8));
        Files.write(siblingFile, "sibling".getBytes(StandardCharsets.UTF_8));
        FileLockServiceImpl lockService = newLockService(true);

        LockResult dirWrite = lockService.acquire(request("op1", FileOperationEnum.MOVE, root.toString(), dir.toString()));
        Assert.assertTrue(dirWrite.isSuccess());

        LockResult childWrite = lockService.acquire(request("op2", FileOperationEnum.MOVE, root.toString(), child.toString()));
        Assert.assertFalse(childWrite.isSuccess());
        Assert.assertTrue(childWrite.getFailReasons().contains(LockFailReason.DIRECTORY_WRITE_LOCKED));

        LockResult childRead = lockService.acquire(request("op3", FileOperationEnum.COPY, null, child.toString()));
        Assert.assertFalse(childRead.isSuccess());
        Assert.assertTrue(childRead.getFailReasons().contains(LockFailReason.DIRECTORY_WRITE_LOCKED));

        LockResult siblingWrite = lockService.acquire(request("op4", FileOperationEnum.MOVE, root.toString(), siblingFile.toString()));
        Assert.assertTrue(siblingWrite.isSuccess());

        lockService.release(request("op1", FileOperationEnum.MOVE, root.toString(), dir.toString()));
        lockService.release(request("op4", FileOperationEnum.MOVE, root.toString(), siblingFile.toString()));

        LockResult childRead2 = lockService.acquire(request("op5", FileOperationEnum.COPY, null, child.toString()));
        Assert.assertTrue(childRead2.isSuccess());
        LockResult parentWrite2 = lockService.acquire(request("op6", FileOperationEnum.MOVE, root.toString(), dir.toString()));
        Assert.assertFalse(parentWrite2.isSuccess());
        Assert.assertTrue(parentWrite2.getFailReasons().contains(LockFailReason.DIRECTORY_READ_LOCKED));
        lockService.release(request("op5", FileOperationEnum.COPY, null, child.toString()));
        LockResult parentWrite3 = lockService.acquire(request("op7", FileOperationEnum.MOVE, root.toString(), dir.toString()));
        Assert.assertTrue(parentWrite3.isSuccess());
        lockService.release(request("op7", FileOperationEnum.MOVE, root.toString(), dir.toString()));
    }

    @Test
    void directoryCopyConflictsWithWriteLockedFileInside() throws Exception {
        Path dir = Files.createTempDirectory("file-lock-subwrite-test");
        Path file = dir.resolve("f.txt");
        Files.write(file, "x".getBytes(StandardCharsets.UTF_8));
        FileLockServiceImpl lockService = newLockService(true);

        // 目录内文件被写锁（正在被移动）
        LockResult fileWrite = lockService.acquire(request("op1", FileOperationEnum.MOVE, dir.toString(), file.toString()));
        Assert.assertTrue(fileWrite.isSuccess());
        // 复制整个目录（读锁）应被子树内的写锁拦下
        LockResult dirRead = lockService.acquire(request("op2", FileOperationEnum.COPY, null, dir.toString()));
        Assert.assertFalse(dirRead.isSuccess());
        Assert.assertTrue(dirRead.getFailReasons().contains(LockFailReason.DIRECTORY_WRITE_LOCKED));

        lockService.release(request("op1", FileOperationEnum.MOVE, dir.toString(), file.toString()));
        // 释放后复制目录成功
        LockResult dirRead2 = lockService.acquire(request("op3", FileOperationEnum.COPY, null, dir.toString()));
        Assert.assertTrue(dirRead2.isSuccess());
        lockService.release(request("op3", FileOperationEnum.COPY, null, dir.toString()));
    }

    @Test
    void conflictOnAnyPathDoesNotPartiallyAcquireLocks() throws Exception {
        Path dir = Files.createTempDirectory("file-lock-partial-test");
        Path a = dir.resolve("a.txt");
        Path b = dir.resolve("b.txt");
        Files.write(a, "a".getBytes(StandardCharsets.UTF_8));
        Files.write(b, "b".getBytes(StandardCharsets.UTF_8));
        FileLockServiceImpl lockService = newLockService(true);

        LockResult held = lockService.acquire(request("op-holder", FileOperationEnum.MOVE, dir.toString(), b.toString()));
        Assert.assertTrue(held.isSuccess());

        LockResult failed = lockService.acquire(request("op-batch", FileOperationEnum.MOVE, dir.toString(),
                a.toString(), b.toString()));
        Assert.assertFalse(failed.isSuccess());

        // b 冲突导致整批失败，a 不应被部分加锁
        LockResult aLock = lockService.acquire(request("op-a", FileOperationEnum.MOVE, dir.toString(), a.toString()));
        Assert.assertTrue(aLock.isSuccess());
        lockService.release(request("op-a", FileOperationEnum.MOVE, dir.toString(), a.toString()));
        lockService.release(request("op-holder", FileOperationEnum.MOVE, dir.toString(), b.toString()));
    }

    @Test
    void permissionRejectReturnsReasonWithoutAcquiringLock() throws Exception {
        Path dir = Files.createTempDirectory("file-lock-permission-test");
        Path file = dir.resolve("protected.txt");
        Files.write(file, "x".getBytes(StandardCharsets.UTF_8));

        FileLockServiceImpl denied = newLockService(false);
        LockResult deniedResult = denied.acquire(request("op1", FileOperationEnum.MOVE, dir.toString(), file.toString()));
        Assert.assertFalse(deniedResult.isSuccess());
        Assert.assertTrue(deniedResult.getFailReasons().contains(LockFailReason.PERMISSION_REJECT));

        FileLockServiceImpl allowed = newLockService(true);
        LockResult allowedResult = allowed.acquire(request("op2", FileOperationEnum.MOVE, dir.toString(), file.toString()));
        Assert.assertTrue(allowedResult.isSuccess());
        allowed.release(request("op2", FileOperationEnum.MOVE, dir.toString(), file.toString()));
    }

    @Test
    void coreCopyMoveSkipsExistingTarget() throws Exception {
        Path dir = Files.createTempDirectory("file-core-op-test");
        Path source = dir.resolve("source.txt");
        byte[] content = "hello file operation".getBytes(StandardCharsets.UTF_8);
        Files.write(source, content);
        CoreFileOperationServiceImpl core = new CoreFileOperationServiceImpl();

        Path copyTarget = dir.resolve("copy.txt");
        Assert.assertEquals(CoreFileOperationService.ItemResult.SUCCESS,
                core.copyFile(source.toString(), copyTarget.toString()));
        Assert.assertArrayEquals(content, Files.readAllBytes(copyTarget));

        Assert.assertEquals(CoreFileOperationService.ItemResult.SKIP,
                core.copyFile(source.toString(), copyTarget.toString()));

        Path moveTarget = dir.resolve("moved.txt");
        Assert.assertEquals(CoreFileOperationService.ItemResult.SUCCESS,
                core.moveFile(source.toString(), moveTarget.toString()));
        Assert.assertFalse(Files.exists(source));
        Assert.assertArrayEquals(content, Files.readAllBytes(moveTarget));
    }

    @Test
    void coreCopyAndMoveSamePathSkipsAndKeepsSource() throws Exception {
        Path dir = Files.createTempDirectory("file-core-self-test");
        Path source = dir.resolve("same.txt");
        byte[] content = "keep me".getBytes(StandardCharsets.UTF_8);
        Files.write(source, content);
        CoreFileOperationServiceImpl core = new CoreFileOperationServiceImpl();

        Assert.assertEquals(CoreFileOperationService.ItemResult.SKIP,
                core.copyFile(source.toString(), source.toString()));
        Assert.assertTrue(Files.exists(source));
        Assert.assertArrayEquals(content, Files.readAllBytes(source));

        Assert.assertEquals(CoreFileOperationService.ItemResult.SKIP,
                core.moveFile(source.toString(), source.toString()));
        Assert.assertTrue(Files.exists(source));
        Assert.assertArrayEquals(content, Files.readAllBytes(source));
    }

    @Test
    void scanTreeRespectsDepthAndCountLimits() throws Exception {
        Path chain = Files.createTempDirectory("file-scan-chain");
        Path current = chain;
        for (int i = 0; i < 10; i++) {
            current = Files.createDirectory(current.resolve("d" + i));
            Files.write(current.resolve("f.txt"), "x".getBytes(StandardCharsets.UTF_8));
        }
        Path flat = Files.createTempDirectory("file-scan-flat");
        for (int i = 0; i < 10; i++) {
            Files.write(flat.resolve("f" + i + ".txt"), "x".getBytes(StandardCharsets.UTF_8));
        }

        // 不限制：chain 根目录 + 10 层目录 + 10 层文件 = 21
        TreeStats full = FileOperationUtils.scanTree(chain, true, -1, -1);
        Assert.assertEquals(21, full.getCount());
        Assert.assertEquals(11, full.getFolderCount());
        Assert.assertFalse(full.isTruncated());

        // 深度限制 3：根目录 + d0..d2 + d0/d1 下的 f.txt = 6，d2 下的文件不再扫描
        TreeStats shallow = FileOperationUtils.scanTree(chain, true, 3, -1);
        Assert.assertEquals(6, shallow.getCount());
        Assert.assertFalse(shallow.isTruncated());

        // 数量限制 5：flat 目录自身 + 前 4 个文件后达到上限，标记 truncated
        TreeStats limited = FileOperationUtils.scanTree(flat, true, -1, 5);
        Assert.assertEquals(5, limited.getCount());
        Assert.assertTrue(limited.isTruncated());
    }

    @Test
    void duplicatePathsAndChildPathsAreCoveredByRecursiveDirectoryLock() throws Exception {
        Path dir = Files.createTempDirectory("file-lock-dedupe-test");
        Path parent = Files.createDirectory(dir.resolve("parent"));
        Path child = parent.resolve("child.txt");
        Files.write(child, "x".getBytes(StandardCharsets.UTF_8));
        FileLockServiceImpl lockService = newLockService(true);

        LockResult result = lockService.acquire(request("op1", FileOperationEnum.MOVE, dir.toString(),
                parent.toString(), child.toString(), parent.toString()));
        Assert.assertTrue(result.isSuccess());
        // 目录递归锁覆盖子路径，另一个任务操作子文件应冲突
        LockResult childResult = lockService.acquire(request("op2", FileOperationEnum.MOVE, dir.toString(), child.toString()));
        Assert.assertFalse(childResult.isSuccess());
        lockService.release(request("op1", FileOperationEnum.MOVE, dir.toString(),
                parent.toString(), child.toString(), parent.toString()));
        // 释放后同一路径再次获取成功
        LockResult afterRelease = lockService.acquire(request("op3", FileOperationEnum.MOVE, dir.toString(), child.toString()));
        Assert.assertTrue(afterRelease.isSuccess());
        lockService.release(request("op3", FileOperationEnum.MOVE, dir.toString(), child.toString()));
    }


    @Test
    void requestEntityValidation() {
        FileOperationRequest empty = new FileOperationRequest();
        Set<String> emptyMessages = validateMessages(empty);
        Assert.assertTrue(emptyMessages.contains("Operation must not be null"));
        Assert.assertTrue(emptyMessages.contains("pathList must not be empty"));

        empty.setOperation(FileOperationEnum.COPY);
        empty.setTargetPath("/tmp");
        empty.setPathList(Arrays.asList(" "));
        Assert.assertTrue(validateMessages(empty).contains("pathList must not contain blank path"));

        empty.setPathList(Arrays.asList("/tmp/a"));
        empty.setTargetPath(null);
        Assert.assertTrue(validateMessages(empty).contains("targetPath is required for non-DELETE operation"));

        FileOperationRequest deleteReq = new FileOperationRequest();
        deleteReq.setOperation(FileOperationEnum.DELETE);
        deleteReq.setPathList(Arrays.asList("/tmp/a"));
        deleteReq.setTargetPath("/tmp/should-be-empty");
        Assert.assertTrue(validateMessages(deleteReq).contains("targetPath must be empty for DELETE operation"));
        deleteReq.setTargetPath(null);
        Assert.assertTrue(validateMessages(deleteReq).isEmpty());

        FileOperationRequest tooMany = new FileOperationRequest();
        tooMany.setOperation(FileOperationEnum.COPY);
        tooMany.setTargetPath("/tmp");
        ArrayList<String> many = new ArrayList<>();
        for (int i = 0; i < 1001; i++) many.add("/tmp/f" + i);
        tooMany.setPathList(many);
        Assert.assertTrue(validateMessages(tooMany).contains("Too many selected paths, max 1000"));
    }

    private Set<String> validateMessages(FileOperationRequest request) {
        return Validation.buildDefaultValidatorFactory().getValidator().validate(request)
                .stream().map(ConstraintViolation::getMessage).collect(Collectors.toSet());
    }

    private FileLockServiceImpl newLockService(boolean allowPermission) throws Exception {
        FileLockServiceImpl lockService = new FileLockServiceImpl();
        setField(lockService, "filePermissionService", fakePermissionService(allowPermission));
        return lockService;
    }

    private void setField(Object target, String name, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    private FilePermissionService fakePermissionService(boolean allow) {
        return (FilePermissionService) Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{FilePermissionService.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("checkPermission")) return allow;
                    if (method.getName().equals("isPathExplicitlyProtected")) return false;
                    if (method.getName().equals("toString")) return "fakePermissionService";
                    if (method.getName().equals("hashCode")) return 1;
                    if (method.getName().equals("equals")) return proxy == args[0];
                    return null;
                });
    }


    @Test
    void coreCopyOfMissingFileThrowsIOExceptionInsteadOfSwallowing() throws Exception {
        Path dir = Files.createTempDirectory("file-core-fail-test");
        Path missing = dir.resolve("missing.txt");
        Path target = dir.resolve("target.txt");
        CoreFileOperationServiceImpl core = new CoreFileOperationServiceImpl();
        try {
            core.copyFile(missing.toString(), target.toString());
            Assert.fail("expected IOException");
        } catch (java.nio.file.NoSuchFileException e) {
            // 源文件缺失必须直接抛出，不能吞掉
        }
        Assert.assertFalse(Files.exists(target));
    }

    @Test
    void coreCopyAndMoveSymlinkOnlyOperateLinkItself() throws Exception {
        Path dir = Files.createTempDirectory("file-core-symlink-test");
        Path real = dir.resolve("real.txt");
        byte[] content = "real-content".getBytes(StandardCharsets.UTF_8);
        Files.write(real, content);
        Path link = dir.resolve("link.txt");
        Files.createSymbolicLink(link, real.getFileName());
        CoreFileOperationServiceImpl core = new CoreFileOperationServiceImpl();

        Path copiedLink = dir.resolve("copied-link.txt");
        Assert.assertEquals(CoreFileOperationService.ItemResult.SUCCESS,
                core.copyFile(link.toString(), copiedLink.toString()));
        Assert.assertTrue(Files.isSymbolicLink(copiedLink));
        Assert.assertEquals(real.getFileName(), Files.readSymbolicLink(copiedLink));
        Assert.assertArrayEquals(content, Files.readAllBytes(real));

        Path movedLink = dir.resolve("moved-link.txt");
        Assert.assertEquals(CoreFileOperationService.ItemResult.SUCCESS,
                core.moveFile(link.toString(), movedLink.toString()));
        Assert.assertFalse(Files.exists(link, LinkOption.NOFOLLOW_LINKS));
        Assert.assertTrue(Files.isSymbolicLink(movedLink));
        Assert.assertEquals(real.getFileName(), Files.readSymbolicLink(movedLink));
        Assert.assertArrayEquals(content, Files.readAllBytes(real));

        Path broken = dir.resolve("broken-link");
        Files.createSymbolicLink(broken, dir.resolve("missing-target"));
        Path brokenCopy = dir.resolve("broken-copy");
        Assert.assertEquals(CoreFileOperationService.ItemResult.SUCCESS,
                core.copyFile(broken.toString(), brokenCopy.toString()));
        Assert.assertTrue(Files.isSymbolicLink(brokenCopy));
        Assert.assertEquals(dir.resolve("missing-target"), Files.readSymbolicLink(brokenCopy));
    }

    @Test
    void scanTreeSharedAccumulatorNeverExceedsMaxCount() throws Exception {
        Path root = Files.createTempDirectory("file-scan-shared-test");
        Path d1 = Files.createDirectory(root.resolve("d1"));
        Path d2 = Files.createDirectory(root.resolve("d2"));
        for (int i = 0; i < 5; i++) {
            Files.write(d1.resolve("a" + i), "x".getBytes(StandardCharsets.UTF_8));
            Files.write(d2.resolve("b" + i), "x".getBytes(StandardCharsets.UTF_8));
        }

        TreeStats stats = FileOperationUtils.scanTree(root, true, -1, 7);
        Assert.assertEquals(7L, stats.getCount());
        Assert.assertTrue(stats.isTruncated());

        long[] accumulated = new long[1];
        TreeStats first = FileOperationUtils.scanTree(d1, true, -1, 7, accumulated);
        Assert.assertEquals(6L, first.getCount());
        Assert.assertFalse(first.isTruncated());
        TreeStats second = FileOperationUtils.scanTree(d2, true, -1, 7, accumulated);
        Assert.assertEquals(1L, second.getCount());
        Assert.assertTrue(second.isTruncated());
        Assert.assertEquals(7L, accumulated[0]);
    }

    @Test
    void cancelMarksProgressCancelledImmediatelyAndTerminalStateIsSticky() {
        FileOperationProgress progress = new FileOperationProgress("op-cancel", "tester",
                FileOperationEnum.COPY, "/tmp");
        progress.getTotalCount().set(10);
        progress.getTotalBytesLength().set(1024);
        Assert.assertEquals(FileOperationStatus.RUNNING, progress.getStatus());

        Assert.assertTrue(progress.cancel());
        Assert.assertEquals(FileOperationStatus.CANCELLED, progress.getStatus());
        Assert.assertTrue(progress.isCancelled());
        Assert.assertTrue(progress.getCompletedTime() > 0);
        // 重复取消返回 false，不会重复改变状态/时间
        Assert.assertFalse(progress.cancel());

        // 工作线程随后结束时的 markCompleted/markFailed 不能把已取消状态覆盖成终态其他状态
        progress.markCompleted();
        Assert.assertEquals(FileOperationStatus.CANCELLED, progress.getStatus());
        progress.markFailed("file.io_error");
        Assert.assertEquals(FileOperationStatus.CANCELLED, progress.getStatus());
        Assert.assertEquals(0L, progress.getFailedCount().get());

        // 已完成的操作不能再取消
        FileOperationProgress done = new FileOperationProgress("op-done", "tester",
                FileOperationEnum.COPY, "/tmp");
        done.markCompleted();
        Assert.assertFalse(done.cancel());
        Assert.assertEquals(FileOperationStatus.COMPLETED, done.getStatus());
    }

    @Test
    void progressResponseComputesFilePercentSpeedAndEta() {
        FileOperationProgress progress = new FileOperationProgress("op-progress", "tester",
                FileOperationEnum.COPY, "/tmp");
        progress.getTotalCount().set(4);
        progress.getTotalBytesLength().set(1000);
        progress.getSuccessCount().set(1);
        progress.getSkipCount().set(1);
        progress.getTransferredBytesLength().set(500);
        progress.getPreviousTransferredBytesLength().set(0);
        progress.getPreviousTimeInMillis().set(1000);
        progress.getCurrentTimeInMillis().set(2000);

        FileOperationResponse response = progress.toResponse();
        Assert.assertEquals(FileOperationStatus.RUNNING, response.getStatus());
        // 成功 1 + 跳过 1，共 4 项 => 50%（跳过项计入进度）
        Assert.assertEquals(50.0, response.getProgressPercentage(), 0.001);
        Assert.assertEquals(500L, response.getTransferSpeed());
        Assert.assertEquals(Long.valueOf(1000L), response.getEstimatedRemainingTime());
        Assert.assertEquals(2000L, response.getCurrentTimeInMillis());
    }

    @Test
    void streamingCopyReportsProgressAndCleansUpOnCancel() throws Exception {
        Path dir = Files.createTempDirectory("file-core-progress-test");
        Path source = dir.resolve("source.bin");
        byte[] content = new byte[2_500_000];
        Arrays.fill(content, (byte) 7);
        Files.write(source, content);
        CoreFileOperationServiceImpl core = new CoreFileOperationServiceImpl();

        Path target = dir.resolve("copy.bin");
        long[] reported = new long[1];
        int[] chunks = new int[1];
        Assert.assertEquals(CoreFileOperationService.ItemResult.SUCCESS,
                core.copyFile(source.toString(), target.toString(), (throwable, delta) -> {
                    Assert.assertNull(throwable);
                    reported[0] += delta;
                    chunks[0]++;
                    return true;
                }));
        Assert.assertEquals(content.length, reported[0]);
        Assert.assertTrue(chunks[0] >= 2);
        Assert.assertArrayEquals(content, Files.readAllBytes(target));

        Path cancelledTarget = dir.resolve("cancelled.bin");
        int[] seen = new int[1];
        CoreFileOperationService.ItemResult cancelled = core.copyFile(source.toString(), cancelledTarget.toString(),
                (throwable, delta) -> {
                    Assert.assertNull(throwable);
                    seen[0]++;
                    return false;
                });
        Assert.assertEquals(CoreFileOperationService.ItemResult.CANCELLED, cancelled);
        Assert.assertEquals(1, seen[0]);
        Assert.assertFalse(Files.exists(cancelledTarget));
        Assert.assertTrue(Files.exists(source));
    }

    @Test
    void copyOperationsToSameTargetPathConflict() throws Exception {
        Path root = Files.createTempDirectory("file-lock-target-test");
        Path dir1 = Files.createDirectory(root.resolve("a"));
        Path dir2 = Files.createDirectory(root.resolve("b"));
        Path target = Files.createDirectory(root.resolve("target"));
        Path f1 = dir1.resolve("same.txt");
        Path f2 = dir2.resolve("same.txt");
        Files.write(f1, "1".getBytes(StandardCharsets.UTF_8));
        Files.write(f2, "2".getBytes(StandardCharsets.UTF_8));
        FileLockServiceImpl lockService = newLockService(true);

        FileOperationRequest first = request("op1", FileOperationEnum.COPY, target.toString(), f1.toString());
        FileOperationRequest second = request("op2", FileOperationEnum.COPY, target.toString(), f2.toString());
        LockResult r1 = lockService.acquire(first);
        Assert.assertTrue(r1.isSuccess());
        LockResult r2 = lockService.acquire(second);
        Assert.assertFalse(r2.isSuccess());
        Assert.assertTrue(r2.getFailReasons().contains(LockFailReason.FILE_WRITE_LOCKED));
        lockService.release(first);
        LockResult r3 = lockService.acquire(second);
        Assert.assertTrue(r3.isSuccess());
        lockService.release(second);
    }

}
