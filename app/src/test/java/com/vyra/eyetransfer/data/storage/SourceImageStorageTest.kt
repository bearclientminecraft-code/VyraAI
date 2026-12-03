package com.vyra.eyetransfer.data.storage

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class SourceImageStorageTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var root: File
    private lateinit var storage: SourceImageStorage

    @Before fun setUp() {
        root = File(tmp.root, "source")
        storage = SourceImageStorage(root)
    }

    private fun bytes(fill: Int, size: Int = 1000) = ByteArray(size) { fill.toByte() }

    private fun commit(s: SourceImageStorage, data: ByteArray, name: String = "photo.jpg"): SourceImageStorage.Stored {
        val staged = s.stage(ByteArrayInputStream(data))
        return s.commit(staged, "jpg", name)
    }

    private fun blobs() = root.listFiles()!!.filter { it.name.startsWith(SourceImageStorage.BLOB_PREFIX) }
    private fun parts() = root.listFiles()!!.filter { it.name.endsWith(SourceImageStorage.PART_SUFFIX) }

    private class FailingMover(private val failOnCall: Int) : FileMover {
        var calls = 0
        override fun move(from: File, to: File) {
            calls++
            if (calls == failOnCall) throw IOException("injected failure on move #$calls")
            AtomicFileMover.move(from, to)
        }
    }

    @Test fun stageCopiesBytesExactly() {
        val data = ByteArray(300_000) { (it * 31).toByte() }
        val staged = storage.stage(ByteArrayInputStream(data))
        assertArrayEquals(data, staged.readBytes())
    }

    @Test fun commitMakesImageCurrent() {
        val stored = commit(storage, bytes(1), "a.jpg")
        assertEquals("a.jpg", storage.current()!!.displayName)
        assertArrayEquals(bytes(1), stored.file.readBytes())
        assertTrue(parts().isEmpty())
    }

    @Test fun successfulReplacementKeepsOnlyTheNewImage() {
        commit(storage, bytes(1), "old.jpg")
        val second = commit(storage, bytes(2), "new.jpg")
        assertEquals("new.jpg", storage.current()!!.displayName)
        assertEquals(second.file, storage.current()!!.file)
        assertEquals(1, blobs().size)
        assertTrue(parts().isEmpty())
    }

    @Test fun failedBlobMoveKeepsPreviousImage() {
        val first = commit(storage, bytes(1), "old.jpg")
        val failing = SourceImageStorage(root, FailingMover(failOnCall = 1))
        val staged = failing.stage(ByteArrayInputStream(bytes(2)))
        try {
            failing.commit(staged, "jpg", "new.jpg"); fail("expected IOException")
        } catch (e: IOException) { /* expected */ }
        val current = SourceImageStorage(root).current()
        assertNotNull(current)
        assertEquals("old.jpg", current!!.displayName)
        assertArrayEquals(bytes(1), current.file.readBytes())
        assertEquals(first.file, current.file)
        assertEquals(1, blobs().size)
        assertTrue(parts().isEmpty())
    }

    @Test fun failedPointerSwapKeepsPreviousImageAndRemovesNewBlob() {
        commit(storage, bytes(1), "old.jpg")
        val failing = SourceImageStorage(root, FailingMover(failOnCall = 2))
        val staged = failing.stage(ByteArrayInputStream(bytes(2)))
        try {
            failing.commit(staged, "jpg", "new.jpg"); fail("expected IOException")
        } catch (e: IOException) { /* expected */ }
        val current = SourceImageStorage(root).current()!!
        assertEquals("old.jpg", current.displayName)
        assertArrayEquals(bytes(1), current.file.readBytes())
        assertEquals(1, blobs().size)
        assertTrue(parts().isEmpty())
    }

    @Test fun failedFirstImportLeavesStorageEmpty() {
        val failing = SourceImageStorage(root, FailingMover(failOnCall = 2))
        val staged = failing.stage(ByteArrayInputStream(bytes(2)))
        try {
            failing.commit(staged, "jpg", "x.jpg"); fail("expected IOException")
        } catch (e: IOException) { /* expected */ }
        assertNull(SourceImageStorage(root).current())
        assertTrue(blobs().isEmpty())
    }

    @Test fun discardRemovesStagedFile() {
        val staged = storage.stage(ByteArrayInputStream(bytes(3)))
        storage.discard(staged)
        assertFalse(staged.exists())
    }

    @Test fun cancellationWhileStagingLeavesNoTempFile() {
        var calls = 0
        try {
            storage.stage(ByteArrayInputStream(ByteArray(1_000_000))) {
                if (++calls == 3) throw CancellationException("cancelled")
            }
            fail("expected cancellation")
        } catch (e: CancellationException) { /* expected */ }
        assertTrue(parts().isEmpty())
    }

    @Test fun concurrentStagingUsesDistinctFiles() {
        val n = 8
        val pool = Executors.newFixedThreadPool(n)
        val start = CountDownLatch(1)
        val futures = (0 until n).map { i ->
            pool.submit(Callable {
                start.await()
                storage.stage(ByteArrayInputStream(bytes(i, 300_000))) to i
            })
        }
        start.countDown()
        val results = futures.map { it.get(30, TimeUnit.SECONDS) }
        pool.shutdown()
        assertEquals(n, results.map { it.first.absolutePath }.toSet().size)
        for ((file, i) in results) assertTrue(file.readBytes().all { it == i.toByte() })
    }

    @Test fun concurrentImportsEndWithExactlyOneConsistentImage() {
        val n = 8
        val pool = Executors.newFixedThreadPool(n)
        val start = CountDownLatch(1)
        val futures = (0 until n).map { i ->
            pool.submit(Callable {
                start.await()
                commit(storage, bytes(i + 1, 50_000), "img$i.jpg")
            })
        }
        start.countDown()
        futures.forEach { it.get(30, TimeUnit.SECONDS) }
        pool.shutdown()
        assertEquals(1, blobs().size)
        assertTrue(parts().isEmpty())
        val current = storage.current()!!
        val content = current.file.readBytes()
        val first = content[0]
        assertTrue(content.all { it == first })
        assertEquals("img${first - 1}.jpg", current.displayName) // name and bytes come from the same import
    }

    @Test fun recoveryRemovesLeftoversButKeepsCurrentImage() {
        val current = commit(storage, bytes(1), "keep.jpg")
        File(root, "blob-orphan.jpg").writeBytes(bytes(9))
        File(root, "import-123.part").writeBytes(bytes(9))
        File(root, "pointer-456.part").writeBytes(bytes(9))
        val recovered = SourceImageStorage(root).recover()
        assertEquals(current.file, recovered!!.file)
        assertEquals("keep.jpg", recovered.displayName)
        assertEquals(1, blobs().size)
        assertTrue(parts().isEmpty())
    }

    @Test fun recoveryAdoptsNewestBlobWhenPointerIsCorrupt() {
        val stored = commit(storage, bytes(1), "x.jpg")
        File(root, SourceImageStorage.POINTER_NAME).writeText("garbage")
        val recovered = SourceImageStorage(root).recover()
        assertNotNull(recovered)
        assertEquals(stored.file, recovered!!.file)
        assertEquals(stored.file, SourceImageStorage(root).current()!!.file) // pointer was rewritten
    }

    @Test fun recoveryIgnoresPointerThatEscapesTheDirectory() {
        File(root, SourceImageStorage.POINTER_NAME).writeText("blob-../../etc/passwd\nname\n")
        assertNull(SourceImageStorage(root).recover())
    }

    @Test fun recoveryWithNothingStoredReturnsNull() {
        assertNull(storage.recover())
    }

    @Test fun recoveryMigratesMilestoneOneLayout() {
        File(root, "source_original.jpg").writeBytes(bytes(5))
        File(root, "source_name.txt").writeText("old_photo.jpg")
        val recovered = SourceImageStorage(root).recover()!!
        assertEquals("old_photo.jpg", recovered.displayName)
        assertArrayEquals(bytes(5), recovered.file.readBytes())
        assertFalse(File(root, "source_original.jpg").exists())
        assertFalse(File(root, "source_name.txt").exists())
    }

    @Test fun clearRemovesEverythingAndNothingComesBack() {
        commit(storage, bytes(1))
        storage.clear()
        assertNull(storage.current())
        assertTrue(blobs().isEmpty())
        assertNull(SourceImageStorage(root).recover())
    }

    @Test fun displayNameIsSanitized() {
        val stored = commit(storage, bytes(1), "evil\nname\u0000.jpg")
        assertFalse(stored.displayName.contains('\n'))
        assertEquals(stored.displayName, storage.current()!!.displayName)
    }
}
