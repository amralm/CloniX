package dev.cloneforge.patcher

import dev.cloneforge.patcher.sign.ApkAlignAndSignEngine
import dev.cloneforge.patcher.zip.ApkZipMapper
import dev.cloneforge.patcher.zip.NewEntry
import dev.cloneforge.patcher.zip.RawZipEntry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class PatcherHardeningTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    private fun fakeEntry(name: String): RawZipEntry = RawZipEntry(
        name = name,
        method = ApkZipMapper.METHOD_STORED,
        crc = 0L,
        compressedSize = 0L,
        uncompressedSize = 0L,
        dataOffset = 0L,
        dosTime = 0,
        dosDate = 0,
        versionMadeBy = 20,
        versionNeeded = 20,
        internalAttributes = 0,
        externalAttributes = 0L
    )

    @Test
    fun highestDexIndex_ignoresSubdirectoryDexFiles() {
        val entries = listOf(
            fakeEntry("classes.dex"),
            fakeEntry("classes2.dex"),
            fakeEntry("assets/classes9.dex"),
            fakeEntry("res/raw/classes5.dex"),
            fakeEntry("META-INF/MANIFEST.MF")
        )
        assertEquals(2, ApkZipMapper.highestDexIndex(entries))
    }

    @Test
    fun highestDexIndex_handlesEmptyAndMultiDex() {
        assertEquals(0, ApkZipMapper.highestDexIndex(listOf(fakeEntry("AndroidManifest.xml"))))
        assertEquals(
            12,
            ApkZipMapper.highestDexIndex(
                listOf(fakeEntry("classes.dex"), fakeEntry("classes12.dex"), fakeEntry("classes3.dex"))
            )
        )
    }

    @Test
    fun rebuild_alignsSoTo16KB_andResourcesArscTo4B_andSupportsDeflatedFileAppend() {
        val srcApk = tmpDir.newFile("src.apk")
        ZipOutputStream(FileOutputStream(srcApk)).use { zos ->
            zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zos.write("manifest-bytes".toByteArray())
            zos.closeEntry()

            val arscBytes = "arsc-table-payload".toByteArray()
            val arscEntry = ZipEntry("resources.arsc").apply {
                method = ZipEntry.STORED
                size = arscBytes.size.toLong()
                compressedSize = arscBytes.size.toLong()
                crc = java.util.zip.CRC32().apply { update(arscBytes) }.value
            }
            zos.putNextEntry(arscEntry)
            zos.write(arscBytes)
            zos.closeEntry()
        }

        val fakeSoFile = tmpDir.newFile("libfake.so").apply {
            writeBytes(ByteArray(4096) { (it % 251).toByte() })
        }
        val fakeDexFile = tmpDir.newFile("runtime-payload.dex").apply {
            writeBytes("dex\n035\u0000".repeat(200).toByteArray())
        }

        val outApk = File(tmpDir.root, "rebuilt.apk")
        ApkZipMapper.rebuild(
            sourceApk = srcApk,
            outputFile = outApk,
            appended = listOf(
                NewEntry("lib/arm64-v8a/libfake.so", fakeSoFile, ApkZipMapper.METHOD_STORED, 16384),
                NewEntry("classes2.dex", fakeDexFile, ApkZipMapper.METHOD_DEFLATED, 0)
            )
        )

        val rebuiltEntries = ApkZipMapper.listEntries(outApk)
        val soEntry = rebuiltEntries.first { it.name == "lib/arm64-v8a/libfake.so" }
        val arscEntry = rebuiltEntries.first { it.name == "resources.arsc" }
        val dexEntry = rebuiltEntries.first { it.name == "classes2.dex" }

        assertEquals(0L, soEntry.dataOffset % 16384L)
        assertEquals(0L, arscEntry.dataOffset % 4L)
        assertEquals(ApkZipMapper.METHOD_STORED, soEntry.method)
        assertEquals(ApkZipMapper.METHOD_DEFLATED, dexEntry.method)

        ZipFile(outApk).use { zf ->
            assertArrayEquals(
                fakeSoFile.readBytes(),
                zf.getInputStream(zf.getEntry("lib/arm64-v8a/libfake.so")).readBytes()
            )
            assertArrayEquals(
                fakeDexFile.readBytes(),
                zf.getInputStream(zf.getEntry("classes2.dex")).readBytes()
            )
        }
    }

    @Test
    fun selfSignedCertificate_isValidAndPositiveSerial() {
        val engine = ApkAlignAndSignEngine(tmpDir.newFolder("ks"))
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048, SecureRandom())
        val pair = kpg.genKeyPair()

        val cert = engine.generateSelfSignedCertificate(pair)
        assertTrue("Serial must be positive", cert.serialNumber.signum() > 0)
        cert.verify(pair.public)
        cert.checkValidity()
    }

    @Test
    fun cloneSuffix_zeroPadsCorrectly() {
        assertEquals("cf001", CfConstants.cloneSuffix(1))
        assertEquals("cf015", CfConstants.cloneSuffix(15))
        assertEquals("cf123", CfConstants.cloneSuffix(123))
    }
}
