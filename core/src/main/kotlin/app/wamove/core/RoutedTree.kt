package app.wamove.core

/** Uses [main] for everything, except for Android/media once the user picked that folder in Android's folder picker. */
class RoutedTree(private val main: StorageTree) : StorageTree {
    @Volatile
    var picked: StorageTree? = null

    private fun of(path: String) = picked?.takeIf { path == MEDIA || path.startsWith("$MEDIA/") } ?: main

    override val refusesToDeleteFullFolders get() = main.refusesToDeleteFullFolders && picked?.refusesToDeleteFullFolders != false
    override fun reaches(path: String) = of(path).reaches(path)
    override fun stat(path: String) = of(path).stat(path)
    override fun list(path: String) = of(path).list(path)
    override fun openRead(path: String) = of(path).openRead(path)
    override fun createFolder(path: String) = of(path).createFolder(path)
    override fun createFile(path: String) = of(path).createFile(path)
    override fun openAppend(path: String) = of(path).openAppend(path)
    override fun rename(path: String, newName: String) = of(path).rename(path, newName)
    override fun move(from: String, to: String) = of(from) === of(to) && of(from).move(from, to)
    override fun setModified(path: String, millis: Long) = of(path).setModified(path, millis)
    override fun deleteFile(path: String) = of(path).deleteFile(path)
    override fun deleteEmptyFolder(path: String) = of(path).deleteEmptyFolder(path)
    override fun freeBytes() = main.freeBytes()

    companion object {
        const val MEDIA = "Android/media"
    }
}
