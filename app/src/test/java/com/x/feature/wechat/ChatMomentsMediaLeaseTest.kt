package com.x.feature.wechat

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ChatMomentsMediaLeaseTest {
    @Test fun `准备尚未结束时取消不能删除worker仍在写的媒体`() {
        val lease = ChatMomentsMediaLease()
        lease.cancel()
        assertFalse(lease.claimCleanup())
        assertFalse(lease.beginHandoff())
        lease.finishWorker()
        assertTrue(lease.claimCleanup())
        assertFalse(lease.claimCleanup())
    }

    @Test fun `跨线程取消后仍等worker实际完成才独占回收`() {
        val lease = ChatMomentsMediaLease()
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val done = CountDownLatch(1)
        val worker = Thread {
            started.countDown()
            finish.await()
            lease.finishWorker()
            done.countDown()
        }
        worker.start()
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS))
            lease.cancel()
            assertFalse(lease.claimCleanup())
            assertFalse(lease.beginHandoff())
            finish.countDown()
            assertTrue(done.await(5, TimeUnit.SECONDS))
            assertTrue(lease.claimCleanup())
            assertFalse(lease.claimCleanup())
        } finally {
            finish.countDown()
            worker.join(5_000L)
        }
    }

    @Test fun `准备未完成不能交接且准备完成不代表可以清理`() {
        val lease = ChatMomentsMediaLease()
        assertFalse(lease.beginHandoff())
        lease.finishWorker()
        assertFalse(lease.claimCleanup())
        assertTrue(lease.beginHandoff())
        assertFalse(lease.beginHandoff())
    }

    @Test fun `已交宿主的媒体在关闭开关取消后仍保留到编辑器销毁`() {
        val lease = ChatMomentsMediaLease()
        lease.finishWorker()
        assertTrue(lease.beginHandoff())
        lease.cancel()
        assertTrue(lease.isCanceled())
        assertTrue(lease.isHandedToHost())
        assertFalse(lease.claimCleanup())
        lease.hostClosed()
        assertFalse(lease.isHandedToHost())
        assertTrue(lease.claimCleanup())
        assertFalse(lease.claimCleanup())
    }

    @Test fun `原生启动抛错可取消清理且不会保留虚假宿主持有`() {
        val lease = ChatMomentsMediaLease()
        lease.finishWorker()
        assertTrue(lease.beginHandoff())
        lease.handoffFailed()
        lease.cancel()
        assertTrue(lease.claimCleanup())
        assertFalse(lease.beginHandoff())
    }

    @Test fun `取消完成和宿主关闭的重复通知不产生重复清理或复活`() {
        val lease = ChatMomentsMediaLease()
        lease.finishWorker()
        lease.hostClosed()
        lease.cancel()
        lease.finishWorker()
        assertTrue(lease.claimCleanup())
        lease.hostClosed()
        assertFalse(lease.claimCleanup())
        assertFalse(lease.beginHandoff())
    }
}
