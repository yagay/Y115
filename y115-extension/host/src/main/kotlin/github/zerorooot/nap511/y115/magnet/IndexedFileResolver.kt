package github.zerorooot.nap511.y115

import github.zerorooot.nap511.data.model.FileBean
import github.zerorooot.nap511.data.model.PathsBean
import github.zerorooot.nap511.data.repository.FileRepository

internal data class ExactIndexedFile(val entry:PreviewEntry,val paths:List<PathsBean>)
internal object IndexedFileResolver{
    suspend fun resolve(repo:FileRepository,session:SessionGuard,id:String,pick:String):ExactIndexedFile?{
        if(!DirectoryScope.validId(id)||id=="0"||pick.isBlank())return null
        val info=DirectoryRequestGuard.auxiliary{repo.getFileInfo(id)}
        session.requireValid()
        if(info.pickCode!=pick||info.fileName.isBlank()||!MagnetFilter.isVideo(info.fileName,info.playLong>0))return null
        val paths=info.paths.filter{it.fileId!=id}
        if(paths.any{!DirectoryScope.validId(it.fileId)}||paths.map{it.fileId}.distinct().size!=paths.size)return null
        val parent=paths.lastOrNull()?.fileId?:return null
        if(parent=="0")return null
        val file=FileBean(fileId=id,pickCode=pick,name=info.fileName,parentId=parent,categoryId=parent,
            size=info.size,sha1=info.sha1,isVideo=1,playLong=info.playLong.toDouble())
        return ExactIndexedFile(PreviewEntry(file,parent,info.fileName),paths)
    }
}
