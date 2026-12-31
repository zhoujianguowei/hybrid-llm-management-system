package com.grw.xiaobai.hybrid.llm.service;

import com.google.common.util.concurrent.MoreExecutors;
import com.grw.xiaobai.hybrid.llm.entity.file.FileOperationRequest;
import com.grw.xiaobai.hybrid.llm.entity.file.FileOperationResponse;
import com.grw.xiaobai.hybrid.llm.entity.file.FolderSummaryResponse;
import com.grw.xiaobai.hybrid.llm.entity.file.LockResult;
import com.grw.xiaobai.hybrid.llm.entity.user.UserInfo;
import com.grw.xiaobai.hybrid.llm.enums.FileOperationEnum;
import com.grw.xiaobai.hybrid.llm.enums.FileOperationStatus;
import com.grw.xiaobai.hybrid.llm.enums.UserRoleEnum;
import com.grw.xiaobai.hybrid.llm.exception.BusinessLogicException;
import com.grw.xiaobai.hybrid.llm.service.impl.CoreFileOperationServiceImpl;
import com.grw.xiaobai.hybrid.llm.service.impl.FileLockServiceImpl;
import com.grw.xiaobai.hybrid.llm.service.impl.FileManagerServiceImpl;
import com.grw.xiaobai.hybrid.llm.service.impl.FileOperationServiceImpl;
import org.junit.Assert;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

class FileManagerOperationIntegrationTest {

    private static void setField(Object target, String name, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    private UserService fakeUserService() {
        UserInfo user = new UserInfo();
        user.setUsername("tester");
        user.setNickname("Tester");
        user.setRole(UserRoleEnum.admin);
        return (UserService) Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{UserService.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getCurrentUser")) return user;
                    if (method.getName().equals("toString")) return "fakeUserService";
                    if (method.getName().equals("hashCode")) return 1;
                    if (method.getName().equals("equals")) return proxy == args[0];
                    return null;
                });
    }

    private FilePermissionService fakePermissionService() {
        return (FilePermissionService) Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{FilePermissionService.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("checkPermission")) return true;
                    if (method.getName().equals("isPathExplicitlyProtected")) return false;
                    if (method.getName().equals("toString")) return "fakePermissionService";
                    if (method.getName().equals("hashCode")) return 1;
                    if (method.getName().equals("equals")) return proxy == args[0];
                    return null;
                });
    }

    private SystemService fakeSystemService() {
        return (SystemService) Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{SystemService.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("isWindows")) return false;
                    if (method.getName().equals("isLinux")) return true;
                    if (method.getName().equals("isMac")) return false;
                    if (method.getName().equals("getSystem")) return "linux";
                    if (method.getName().equals("toString")) return "fakeSystemService";
                    if (method.getName().equals("hashCode")) return 1;
                    if (method.getName().equals("equals")) return proxy == args[0];
                    return null;
                });
    }

    private FileLockServiceImpl newLockService() throws Exception {
        FileLockServiceImpl lock = new FileLockServiceImpl();
        setField(lock, "filePermissionService", fakePermissionService());
        return lock;
    }

    private FileOperationServiceImpl newOperationService(FileLockServiceImpl lockService) throws Exception {
        FileOperationServiceImpl ops = new FileOperationServiceImpl();
        setField(ops, "userService", fakeUserService());
        setField(ops, "fileLockService", lockService);
        setField(ops, "coreFileOperationService", new CoreFileOperationServiceImpl());
        setField(ops, "fileOperationThreadPoolExecutor", MoreExecutors.newDirectExecutorService());
        return ops;
    }

    private FileManagerServiceImpl newFileManager(FileOperationServiceImpl opService) throws Exception {
        FileManagerServiceImpl fm = new FileManagerServiceImpl();
        setField(fm, "fileOperationService", opService);
        setField(fm, "systemService", fakeSystemService());
        return fm;
    }

    private FileOperationRequest req(String opId, FileOperationEnum op, Path target, Path... paths) {
        FileOperationRequest r = new FileOperationRequest();
        r.setOperationId(opId);
        r.setOperation(op);
        r.setTargetPath(target == null ? null : target.toString());
        r.setPathList(new ArrayList<>());
        for (Path p : paths) r.getPathList().add(p.toString());
        return r;
    }

    @Test
    void copyDirectoryReportsProgressReleasesLockAndCleansRequestMap() throws Exception {
        Path root = Files.createTempDirectory("fm-op-copy-test");
        Path source = Files.createDirectory(root.resolve("source"));
        Files.write(source.resolve("a.txt"), "aaa".getBytes(StandardCharsets.UTF_8));
        Path sub = Files.createDirectory(source.resolve("sub"));
        Files.write(sub.resolve("b.txt"), "bbbb".getBytes(StandardCharsets.UTF_8));
        Path target = Files.createDirectory(root.resolve("target"));

        FileLockServiceImpl lock = newLockService();
        FileOperationServiceImpl ops = newOperationService(lock);
        FileManagerServiceImpl fm = newFileManager(ops);

        FileOperationRequest request = req("op-copy", FileOperationEnum.COPY, target, source);
        FileOperationResponse response = fm.executeOperation(request);
        Assert.assertEquals(FileOperationStatus.COMPLETED, response.getStatus());
        Assert.assertEquals(4L, response.getTotalCount()); // source dir + sub dir + 2 files
        Assert.assertEquals(4L, response.getSuccessCount());
        Assert.assertEquals(0L, response.getFailedCount());
        Assert.assertEquals(7L, response.getTotalBytesLength());
        Assert.assertEquals(7L, response.getTransferredBytesLength());
        Assert.assertTrue(Files.exists(target.resolve("source/a.txt")));
        Assert.assertTrue(Files.exists(target.resolve("source/sub/b.txt")));
        Assert.assertEquals(1, ops.listOperations().size());
        // lock released: same source path can be locked again
        LockResult again = lock.acquire(req("op-lock", FileOperationEnum.MOVE, target, source));
        Assert.assertTrue(again.isSuccess());
        lock.release(req("op-lock", FileOperationEnum.MOVE, target, source));
    }

    @Test
    void skipExistingTargetCountsSkipAndDeleteDirectoryWorks() throws Exception {
        Path root = Files.createTempDirectory("fm-op-skip-test");
        Path source = Files.createDirectory(root.resolve("source"));
        Files.write(source.resolve("a.txt"), "1234".getBytes(StandardCharsets.UTF_8));
        Path target = Files.createDirectory(root.resolve("target"));
        Path existing = Files.createDirectory(target.resolve("source"));
        Files.write(existing.resolve("old.txt"), "old".getBytes(StandardCharsets.UTF_8));

        FileLockServiceImpl lock = newLockService();
        FileOperationServiceImpl ops = newOperationService(lock);
        FileManagerServiceImpl fm = newFileManager(ops);

        FileOperationResponse copyResp = fm.executeOperation(req("op-skip", FileOperationEnum.COPY, target, source));
        Assert.assertEquals(FileOperationStatus.COMPLETED, copyResp.getStatus());
        Assert.assertEquals(2L, copyResp.getTotalCount()); // source dir + file
        Assert.assertEquals(2L, copyResp.getSkipCount());
        Assert.assertEquals(0L, copyResp.getSuccessCount());
        Assert.assertTrue(Files.exists(existing.resolve("old.txt")));

        FileOperationResponse delResp = fm.executeOperation(req("op-del", FileOperationEnum.DELETE, null, source));
        Assert.assertEquals(FileOperationStatus.COMPLETED, delResp.getStatus());
        Assert.assertEquals(2L, delResp.getTotalCount());
        Assert.assertEquals(2L, delResp.getSuccessCount());
        Assert.assertFalse(Files.exists(source));

        FolderSummaryResponse summary = fm.getFolderSummary(target.toString());
        Assert.assertEquals(Long.valueOf(1L), summary.getFolderCount());
        Assert.assertEquals(Long.valueOf(1L), summary.getFileCount());
    }

    @Test
    void lockConflictDoesNotCreateOperationRecord() throws Exception {
        Path root = Files.createTempDirectory("fm-op-lock-test");
        Path source = Files.createDirectory(root.resolve("source"));
        Files.write(source.resolve("a.txt"), "abc".getBytes(StandardCharsets.UTF_8));
        Path target = Files.createDirectory(root.resolve("target"));

        FileLockServiceImpl lock = newLockService();
        FileOperationServiceImpl ops = newOperationService(lock);
        FileManagerServiceImpl fm = newFileManager(ops);

        LockResult held = lock.acquire(req("op-holder", FileOperationEnum.MOVE, target, source));
        Assert.assertTrue(held.isSuccess());
        boolean conflict = false;
        try {
            fm.executeOperation(req("op-conflict", FileOperationEnum.MOVE, target, source));
        } catch (BusinessLogicException e) {
            conflict = true;
            Assert.assertEquals("file.operation_locked", e.getMsgKey());
        }
        Assert.assertTrue(conflict);
        Assert.assertTrue(ops.listOperations().isEmpty());
        lock.release(req("op-holder", FileOperationEnum.MOVE, target, source));
    }

    @Test
    void deleteDirectoryWithSymlinkOnlyDeletesLinkAndKeepsOutsideFiles() throws Exception {
        Path root = Files.createTempDirectory("fm-op-symlink-delete-test");
        Path outside = Files.createDirectory(root.resolve("outside"));
        Path outsideFile = outside.resolve("keep.txt");
        Files.write(outsideFile, "keep".getBytes(StandardCharsets.UTF_8));
        Path selected = Files.createDirectory(root.resolve("selected"));
        Files.createSymbolicLink(selected.resolve("link"), outside);

        FileLockServiceImpl lock = newLockService();
        FileOperationServiceImpl ops = newOperationService(lock);
        FileManagerServiceImpl fm = newFileManager(ops);

        FileOperationResponse resp = fm.executeOperation(req("op-del-link", FileOperationEnum.DELETE, null, selected));
        Assert.assertEquals(FileOperationStatus.COMPLETED, resp.getStatus());
        Assert.assertEquals(2L, resp.getSuccessCount());
        Assert.assertFalse(Files.exists(selected, LinkOption.NOFOLLOW_LINKS));
        Assert.assertTrue(Files.exists(outsideFile));
        Assert.assertEquals("keep", new String(Files.readAllBytes(outsideFile), StandardCharsets.UTF_8));
    }

    @Test
    void copyDirectoryWithSymlinkCopiesLinkItself() throws Exception {
        Path root = Files.createTempDirectory("fm-op-symlink-copy-test");
        Path outside = Files.createDirectory(root.resolve("outside"));
        Files.write(outside.resolve("data.txt"), "data".getBytes(StandardCharsets.UTF_8));
        Path source = Files.createDirectory(root.resolve("source"));
        Path link = source.resolve("link");
        Files.createSymbolicLink(link, outside);
        Path target = Files.createDirectory(root.resolve("target"));

        FileLockServiceImpl lock = newLockService();
        FileOperationServiceImpl ops = newOperationService(lock);
        FileManagerServiceImpl fm = newFileManager(ops);

        FileOperationResponse resp = fm.executeOperation(req("op-copy-link", FileOperationEnum.COPY, target, source));
        Assert.assertEquals(FileOperationStatus.COMPLETED, resp.getStatus());
        Path copiedLink = target.resolve("source").resolve("link");
        Assert.assertTrue(Files.isSymbolicLink(copiedLink));
        Assert.assertFalse(Files.isDirectory(copiedLink, LinkOption.NOFOLLOW_LINKS));
        Assert.assertEquals(outside, Files.readSymbolicLink(copiedLink));
        Assert.assertFalse(Files.exists(target.resolve("source").resolve("data.txt")));
    }

    @Test
    void pathTraversalCannotBypassTargetInsideSourceCheck() throws Exception {
        Path root = Files.createTempDirectory("fm-op-traversal-test");
        Path source = Files.createDirectory(root.resolve("source"));
        Path target = Files.createDirectory(source.resolve("target"));
        Files.createDirectory(root.resolve("dummy"));
        String traversalSource = root.resolve("dummy").resolve("..").resolve("source").toString();

        FileLockServiceImpl lock = newLockService();
        FileOperationServiceImpl ops = newOperationService(lock);
        FileManagerServiceImpl fm = newFileManager(ops);

        boolean rejected = false;
        try {
            fm.executeOperation(req("op-traversal", FileOperationEnum.COPY, target, java.nio.file.Paths.get(traversalSource)));
        } catch (BusinessLogicException e) {
            rejected = true;
            Assert.assertEquals("file.operation_target_invalid", e.getMsgKey());
        }
        Assert.assertTrue(rejected);
        Assert.assertTrue(ops.listOperations().isEmpty());
    }

    @Test
    void rejectedTaskRemovesProgressAndReleasesLock() throws Exception {
        Path root = Files.createTempDirectory("fm-op-reject-test");
        Path source = root.resolve("source.txt");
        Files.write(source, "abc".getBytes(StandardCharsets.UTF_8));
        Path target = Files.createDirectory(root.resolve("target"));

        FileLockServiceImpl lock = newLockService();
        FileOperationServiceImpl ops = newOperationService(lock);
        FileManagerServiceImpl fm = newFileManager(ops);
        setField(ops, "fileOperationThreadPoolExecutor", rejectingExecutor());

        boolean rejected = false;
        try {
            fm.executeOperation(req("op-reject", FileOperationEnum.COPY, target, source));
        } catch (RejectedExecutionException e) {
            rejected = true;
        }
        Assert.assertTrue(rejected);
        Assert.assertTrue(ops.listOperations().isEmpty());

        FileOperationRequest lockReq = req("op-after-reject", FileOperationEnum.MOVE, target, source);
        LockResult again = lock.acquire(lockReq);
        Assert.assertTrue(again.isSuccess());
        lock.release(lockReq);
    }

    @Test
    void cancelOperationImmediatelyMarksCancelledAndWorkerExitKeepsCancelled() throws Exception {
        Path root = Files.createTempDirectory("fm-op-cancel-test");
        Path source = root.resolve("source.txt");
        Files.write(source, "abc".getBytes(StandardCharsets.UTF_8));
        Path target = Files.createDirectory(root.resolve("target"));

        FileLockServiceImpl lock = newLockService();
        FileOperationServiceImpl ops = newOperationService(lock);
        FileManagerServiceImpl fm = newFileManager(ops);
        List<Runnable> queuedTasks = new ArrayList<>();
        setField(ops, "fileOperationThreadPoolExecutor", capturingExecutor(queuedTasks));

        FileOperationResponse response = fm.executeOperation(
                req("op-cancel-queued", FileOperationEnum.COPY, target, source));
        Assert.assertEquals(FileOperationStatus.RUNNING, response.getStatus());
        String operationId = response.getOperationId();

        // 取消接口调用后列表状态立刻变为 CANCELLED（无需等待工作线程）
        Assert.assertTrue(ops.cancelOperation(operationId));
        Assert.assertEquals(1, ops.listOperations().size());
        Assert.assertEquals(FileOperationStatus.CANCELLED, ops.listOperations().get(0).getStatus());
        Assert.assertFalse(ops.cancelOperation(operationId));

        // 工作线程随后运行到检查点退出，状态保持 CANCELLED 并释放锁
        Assert.assertEquals(1, queuedTasks.size());
        queuedTasks.get(0).run();
        Assert.assertEquals(FileOperationStatus.CANCELLED, ops.listOperations().get(0).getStatus());
        FileOperationRequest lockReq = req("op-after-cancel", FileOperationEnum.MOVE, target, source);
        LockResult again = lock.acquire(lockReq);
        Assert.assertTrue(again.isSuccess());
        lock.release(lockReq);
    }

    private ExecutorService capturingExecutor(List<Runnable> queuedTasks) {
        return new AbstractExecutorService() {
            @Override
            public void execute(Runnable command) {
                queuedTasks.add(command);
            }

            @Override
            public void shutdown() {
            }

            @Override
            public List<Runnable> shutdownNow() {
                return new ArrayList<>();
            }

            @Override
            public boolean isShutdown() {
                return false;
            }

            @Override
            public boolean isTerminated() {
                return false;
            }

            @Override
            public boolean awaitTermination(long timeout, TimeUnit unit) {
                return false;
            }
        };
    }

    private ExecutorService rejectingExecutor() {
        return new AbstractExecutorService() {
            @Override
            public void execute(Runnable command) {
                throw new RejectedExecutionException("queue full");
            }

            @Override
            public void shutdown() {
            }

            @Override
            public List<Runnable> shutdownNow() {
                return new ArrayList<>();
            }

            @Override
            public boolean isShutdown() {
                return false;
            }

            @Override
            public boolean isTerminated() {
                return false;
            }

            @Override
            public boolean awaitTermination(long timeout, TimeUnit unit) {
                return false;
            }
        };
    }
}
