package github.zerorooot.nap511.y115
import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.SystemClock
import okhttp3.Interceptor
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

object UnifiedLog {
    @Volatile private var root:File?=null
    @Volatile var enabled=true
        private set
    private var prefs:android.content.SharedPreferences?=null
    private val lock=Any()
    private val dropped=AtomicLong()
    private val queue=ThreadPoolExecutor(1,1,10,TimeUnit.SECONDS,ArrayBlockingQueue(512),
        {r->Thread(r,"Y115-diagnostics").apply{isDaemon=true}},
        {_,_->dropped.incrementAndGet()})
    private const val LIMIT=512*1024L
    fun init(app:Application){
        if(root!=null)return
        root=File(app.noBackupFilesDir,"diagnostics").apply{mkdirs()}
        prefs=app.getSharedPreferences("y115_logging",0)
        enabled=prefs?.getBoolean("enabled",true)?:true
        event("app","start")
        app.registerActivityLifecycleCallbacks(object:Application.ActivityLifecycleCallbacks{
            override fun onActivityCreated(a:Activity,s:Bundle?){event("screen",a.javaClass.simpleName+".created")}
            override fun onActivityResumed(a:Activity){event("screen",a.javaClass.simpleName+".resumed")}
            override fun onActivityDestroyed(a:Activity){event("screen",a.javaClass.simpleName+".destroyed")}
            override fun onActivityStarted(a:Activity){}
            override fun onActivityPaused(a:Activity){}
            override fun onActivityStopped(a:Activity){}
            override fun onActivitySaveInstanceState(a:Activity,s:Bundle){}
        })
        val previous=Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler{thread,error->
            if(enabled)runCatching{
                append(line("crash",LogSafety.errorType(error),null,null,null))
                error.stackTrace.filter{it.className.startsWith("github.zerorooot.nap511.")}.take(8).forEach{
                    append(line("crash",LogSafety.symbol(it.className.substringAfterLast('.'))+"."+LogSafety.symbol(it.methodName),it.lineNumber,null,null))
                }
            }
            previous?.uncaughtException(thread,error) ?: android.os.Process.killProcess(android.os.Process.myPid())
        }
    }
    fun setEnabled(value:Boolean){enabled=value;prefs?.edit()?.putBoolean("enabled",value)?.apply()}
    private fun line(group:String,action:String,code:Int?,elapsed:Long?,error:Throwable?)=
        "${System.currentTimeMillis()} ${LogSafety.symbol(group)} ${LogSafety.symbol(action)}"+
            (code?.let{" code=$it"}?:"")+(elapsed?.let{" ms=${it.coerceAtLeast(0)}"}?:"")+
            (error?.let{" error=${LogSafety.errorType(it)}"}?:"")+"\n"
    fun event(group:String,action:String,code:Int?=null,elapsed:Long?=null,error:Throwable?=null){
        if(!enabled||root==null)return
        val value=line(group,action,code,elapsed,error)
        queue.execute{if(enabled)runCatching{append(value)}}
    }
    private fun append(value:String)=synchronized(lock){
        val dir=root?:return@synchronized
        val current=File(dir,"current.log");val previous=File(dir,"previous.log")
        if(current.length()+value.toByteArray().size>LIMIT){
            previous.delete()
            if(!current.renameTo(previous))current.delete()
        }
        current.appendText(value)
    }
    fun snapshot():String=synchronized(lock){
        val dir=root?:return@synchronized ""
        val result=listOf("previous.log","current.log").joinToString(""){name->
            val file=File(dir,name)
            if(file.isFile&&file.length()<=LIMIT+1024)file.readText() else ""
        }
        "Y115 diagnostic report\nAndroid SDK=${android.os.Build.VERSION.SDK_INT}\nDropped events=${dropped.get()}\n"+result
    }
    fun clear(){
        queue.execute{synchronized(lock){root?.let{File(it,"previous.log").delete();File(it,"current.log").delete()};dropped.set(0)}}
    }
    fun network(group:String)=Interceptor{chain->
        val request=chain.request()
        val start=SystemClock.elapsedRealtime()
        val invocation=request.tag(retrofit2.Invocation::class.java)
        val operation=invocation?.method()?.name?.let(LogSafety::symbol) ?: LogSafety.operation(request.url.pathSegments,
            request.url.queryParameter("ct"),request.url.queryParameter("ac"))
        val action="site"+LogSafety.site(request.url.host)+"."+operation+"."+LogSafety.symbol(request.method)
        event(group,action+".start")
        try{chain.proceed(request).also{event(group,action,it.code,SystemClock.elapsedRealtime()-start)}}
        catch(t:Throwable){event(group,action,elapsed=SystemClock.elapsedRealtime()-start,error=t);throw t}
    }
}
