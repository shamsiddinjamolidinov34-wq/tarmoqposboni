package uz.tarmoqposboni

import android.app.Application
import android.content.Context
import androidx.room.Room
import uz.tarmoqposboni.data.AppDao
import uz.tarmoqposboni.data.AppDatabase
import uz.tarmoqposboni.data.Prefs

class App : Application() {
    private val db by lazy { Room.databaseBuilder(this, AppDatabase::class.java, "posbon.db").build() }
    val dao: AppDao get() = db.dao()
    val prefs by lazy { Prefs(this) }
}

val Context.app: App get() = applicationContext as App
