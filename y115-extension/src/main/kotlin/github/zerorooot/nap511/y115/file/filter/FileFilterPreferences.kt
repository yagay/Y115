package github.zerorooot.nap511.y115

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Per-account local search/filter history. No credentials or cloud upload. */
class FileFilterPreferences(context:Context,private val account:String){
    private val prefs=context.applicationContext.getSharedPreferences("y115_file_filter_history_v1",0)
    private fun key(kind:String)=account+":"+kind
    private fun filterJson(value:FileFilterState)=JSONObject().put("type",value.type).put("min",value.minimum).put("max",value.maximum)
    private fun decode(o:JSONObject)=FileFilterState(o.optInt("type"),o.optInt("min"),o.optInt("max")).takeIf{it.valid}
    private fun array(kind:String)=runCatching{JSONArray(prefs.getString(key(kind),"[]"))}.getOrDefault(JSONArray())
    fun filters():List<FileFilterState>{
        if(account.isBlank())return emptyList()
        val a=array("filters")
        return (0 until a.length()).mapNotNull{a.optJSONObject(it)?.let(::decode)}.distinct().take(50)
    }
    fun searches():List<FileSearchRecord>{
        if(account.isBlank())return emptyList()
        val a=array("searches")
        return (0 until a.length()).mapNotNull{a.optJSONObject(it)?.let{o->
            val keyword=o.optString("keyword").takeIf{it.isNotBlank()&&it.length<=512}
            val filter=o.optJSONObject("filter")?.let(::decode)
            if(keyword!=null&&filter!=null)FileSearchRecord(keyword,filter)else null
        }}.distinct().take(100)
    }
    fun saveFilter(value:FileFilterState){
        if(account.isBlank()||!value.valid)return
        writeFilters(FileHistoryPolicy.recent(filters(),value,50))
    }
    private fun writeFilters(values:List<FileFilterState>){
        if(account.isBlank())return
        val a=JSONArray();values.forEach{a.put(filterJson(it))}
        prefs.edit().putString(key("filters"),a.toString()).apply()
    }
    private fun writeSearches(values:List<FileSearchRecord>){
        if(account.isBlank())return
        val a=JSONArray();values.forEach{a.put(JSONObject().put("keyword",it.keyword).put("filter",filterJson(it.filter)))}
        prefs.edit().putString(key("searches"),a.toString()).apply()
    }
    fun saveSearch(value:FileSearchRecord){
        if(account.isBlank()||value.keyword.isBlank()||value.keyword.length>512||!value.filter.valid)return
        writeSearches(FileHistoryPolicy.recent(searches(),value,100))
    }
    fun removeSearch(value:FileSearchRecord)=writeSearches(searches().filterNot{it==value})
    fun removeFilter(value:FileFilterState)=writeFilters(filters().filterNot{it==value})
    fun clearSearches()=writeSearches(emptyList())
    fun clearFilters()=writeFilters(emptyList())
}
