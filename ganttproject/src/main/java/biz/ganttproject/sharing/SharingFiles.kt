/*
Copyright 2026 Ubiqam

This file is part of GanttProject, an opensource project management tool.

GanttProject is free software: you can redistribute it and/or modify
it under the terms of the GNU General Public License as published by
 the Free Software Foundation, either version 3 of the License, or
 (at your option) any later version.

GanttProject is distributed in the hope that it will be useful,
but WITHOUT ANY WARRANTY; without even the implied warranty of
MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
GNU General Public License for more details.

You should have received a copy of the GNU General Public License
along with GanttProject.  If not, see <http://www.gnu.org/licenses/>.
*/
package biz.ganttproject.sharing

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** A short fingerprint of a file's content: equal contents have equal fingerprints. */
fun fingerprint(bytes: ByteArray): String =
  MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }.take(32)

/**
 * A clash that a save settled: whose value won and whose lost. People are given by their ids. The clash came up in
 * a merge that started from the version [from] and took in the loser's version [loserVersion]; that merge, done
 * again with the other choice, restores the loser's value.
 */
@Serializable
data class Settled(
  val id: String,
  val item: String,
  val field: String? = null,
  val winner: String,
  val loser: String,
  val winnerValue: String? = null,
  val loserValue: String? = null,
  val from: String? = null,
  val loserVersion: String? = null,
)

/**
 * One save: the fingerprint of the version written and of the versions it was based on. A merged save is based on
 * the saver's base first, then on the version it merged with. [savedAt] is the saver's own clock, shown, never compared.
 */
@Serializable
data class SaveRecord(
  val version: String,
  val basedOn: List<String> = emptyList(),
  val settled: List<Settled> = emptyList(),
  val savedAt: Long = 0,
)

/**
 * The file of one person on one computer in the sharing folder. Only its owner writes it. The counter goes up every
 * 30 seconds while the project is open, so others can tell an app that stopped without closing.
 */
@Serializable
data class PersonFile(
  val name: String,
  val computer: String,
  val app: String = "",
  val open: Boolean = false,
  val counter: Long = 0,
  val saves: List<SaveRecord> = emptyList(),
) {
  val id: String get() = personId(name, computer)
}

/** The id of a person on a computer, which is also the name of their file in the sharing folder. */
fun personId(name: String, computer: String): String = safeFileName("$name on $computer")

/** [name] without the characters that Windows, OneDrive or SharePoint refuse in a file name. */
internal fun safeFileName(name: String): String =
  name.replace(Regex("""[\\/:*?"<>|#%\u0000-\u001f]"""), "_").trim().trimEnd('.').ifEmpty { "_" }

private val json = Json {
  ignoreUnknownKeys = true
  encodeDefaults = true
  prettyPrint = true
}

/** The sharing folder next to a project file, for example "gen5 sharing" next to gen5.gan. */
class SharingFolder(val folder: File) {
  companion object {
    /** The sharing folder of the project file [projectFile]. */
    fun of(projectFile: File): SharingFolder =
      SharingFolder(File(projectFile.absoluteFile.parentFile, projectFile.nameWithoutExtension + " sharing"))
  }

  /** Everyone's person files, by id. A file that can't be read now (still being written or synced) is left out. */
  fun readAll(): Map<String, PersonFile> {
    val files = folder.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return emptyMap()
    return files.mapNotNull { file ->
      try {
        json.decodeFromString(PersonFile.serializer(), file.readText())
      } catch (e: Exception) {
        null
      }
    }.associateBy { it.id }
  }

  fun read(id: String): PersonFile? = try {
    File(folder, "$id.json").takeIf { it.isFile }?.readText()?.let { json.decodeFromString(PersonFile.serializer(), it) }
  } catch (e: Exception) {
    null
  }

  @Throws(IOException::class)
  fun write(person: PersonFile) {
    if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Can't create the sharing folder $folder")
    File(folder, "${person.id}.json").writeText(json.encodeToString(PersonFile.serializer(), person))
  }
}

/** What the app remembers about a shared project between sessions, in its own folder. */
@Serializable
data class StoreState(
  /** The version the open project was last opened, saved or refreshed from: the base of the next merge. */
  val base: String? = null,
  /** The last version this app wrote. */
  val lastWritten: String? = null,
  /** A version this app was writing; set before writing and cleared after, so a crash in between can be repaired. */
  val pendingWrite: String? = null,
  /** Clashes settled here since the last save, reported with the next save. */
  val toReport: List<Settled> = emptyList(),
  /**
   * Saves of this app that never made it into the file (replaced, or turned into conflict copies) and that are now
   * merged into the open project: the next save is based on them too.
   */
  val absorbed: List<String> = emptyList(),
  /** The versions the open project was based on, the newest last. */
  val bases: List<String> = emptyList(),
  /** Saves of earlier sessions not yet known to be in the file, nor merged back into the open project. */
  val unchecked: List<String> = emptyList(),
)

/** A save record as this app saw it in someone's person file, kept after it drops out of that file. */
@Serializable
data class KnownSave(val record: SaveRecord, val name: String, val computer: String, val seen: Long)

/** A value that lost a clash, kept for Help → Recover. */
@Serializable
data class LostValue(val time: Long, val item: String, val field: String? = null, val value: String? = null, val winner: String = "")

/**
 * The app's own record of a shared project, on this computer and not on OneDrive: every version of the file it has
 * seen or written, and every value that lost a clash, for [KEEP_DAYS] days.
 */
class SharingStore(val dir: File) {
  private val versions = File(dir, "versions")
  private val stateFile = File(dir, "state.json")
  private val lostFile = File(dir, "lost.jsonl")
  private val savesFile = File(dir, "saves.json")

  /** Every save record this app has seen, by version. */
  var knownSaves: List<KnownSave>
    get() = try {
      if (savesFile.isFile) json.decodeFromString(ListSerializer(KnownSave.serializer()), savesFile.readText()) else emptyList()
    } catch (e: Exception) {
      emptyList()
    }
    set(value) {
      try {
        dir.mkdirs()
        savesFile.writeText(Json.encodeToString(ListSerializer(KnownSave.serializer()), value))
      } catch (e: IOException) {
        // The record is a safety net; a failure to keep it doesn't stop the work.
      }
    }

  /** Keeps [bytes] and returns their fingerprint. */
  fun put(bytes: ByteArray): String {
    val fp = fingerprint(bytes)
    val file = File(versions, "$fp.gan")
    try {
      if (!file.isFile) {
        versions.mkdirs()
        val temp = File(versions, "$fp.tmp")
        temp.writeBytes(bytes)
        if (!temp.renameTo(file)) temp.delete()
      } else {
        file.setLastModified(System.currentTimeMillis())
      }
    } catch (e: IOException) {
      // The record is a safety net; a failure to keep a version doesn't stop the work.
    }
    return fp
  }

  fun get(fp: String): ByteArray? = File(versions, "$fp.gan").takeIf { it.isFile }?.let {
    try {
      it.readBytes()
    } catch (e: IOException) {
      null
    }
  }

  fun has(fp: String): Boolean = File(versions, "$fp.gan").isFile

  /** The kept versions, the newest first. */
  fun versionFiles(): List<File> =
    versions.listFiles { f -> f.name.endsWith(".gan") }?.sortedByDescending { it.lastModified() } ?: emptyList()

  var state: StoreState
    get() = try {
      if (stateFile.isFile) json.decodeFromString(StoreState.serializer(), stateFile.readText()) else StoreState()
    } catch (e: Exception) {
      StoreState()
    }
    set(value) {
      try {
        dir.mkdirs()
        stateFile.writeText(json.encodeToString(StoreState.serializer(), value))
      } catch (e: IOException) {
        // As above.
      }
    }

  fun addLost(values: List<LostValue>) {
    if (values.isEmpty()) return
    try {
      dir.mkdirs()
      lostFile.appendText(values.joinToString("") { Json.encodeToString(LostValue.serializer(), it) + "\n" })
    } catch (e: IOException) {
      // As above.
    }
  }

  fun lostValues(): List<LostValue> = try {
    if (!lostFile.isFile) emptyList() else lostFile.readLines().mapNotNull { line ->
      try {
        Json.decodeFromString(LostValue.serializer(), line)
      } catch (e: Exception) {
        null
      }
    }
  } catch (e: IOException) {
    emptyList()
  }

  /** Forgets what is older than [KEEP_DAYS] days, except the versions in [keep]. */
  fun prune(now: Long, keep: Set<String>) {
    val limit = now - KEEP_DAYS * 24L * 3600 * 1000
    versionFiles().filter { it.lastModified() < limit && it.nameWithoutExtension !in keep }.forEach { it.delete() }
    knownSaves.let { saves -> if (saves.any { it.seen < limit }) knownSaves = saves.filter { it.seen >= limit } }
    val lost = lostValues()
    if (lost.any { it.time < limit }) {
      try {
        lostFile.writeText(lost.filter { it.time >= limit }.joinToString("") { Json.encodeToString(LostValue.serializer(), it) + "\n" })
      } catch (e: IOException) {
        // As above.
      }
    }
  }

  companion object {
    const val KEEP_DAYS = 30

    /** The store of the project file [projectFile] in the app's folder [appDir]. */
    fun of(appDir: File, projectFile: File): SharingStore {
      val path = try {
        projectFile.canonicalPath
      } catch (e: IOException) {
        projectFile.absolutePath
      }
      return SharingStore(File(File(appDir, "sharing"), fingerprint(path.toByteArray()).take(16)))
    }
  }
}

/** Thrown when the project file changed after it was read, so writing it would lose someone's save. */
class LostUpdateException(message: String) : IOException(message)

/**
 * Writes [bytes] in place into [file], as GanttProject does, which keeps OneDrive's version history; but only if the
 * file's content is still [expected] (no check when null). Reads the file back to confirm.
 */
@Throws(IOException::class)
fun writeInPlace(file: File, bytes: ByteArray, expected: String?) {
  if (expected != null) {
    val now = try {
      file.readBytes()
    } catch (e: IOException) {
      null
    }
    if (now == null || fingerprint(now) != expected) {
      throw LostUpdateException("The project file changed after it was read")
    }
  }
  file.writeBytes(bytes)
  if (!file.readBytes().contentEquals(bytes)) {
    throw IOException("After writing, the project file differs from what was written")
  }
}
