package com.example.repositories

import android.content.Context
import com.example.R
import com.google.firebase.firestore.FirebaseFirestore

object SaathFirestoreProvider {
    fun getInstance(context: Context): FirebaseFirestore {
        val databaseId = context.applicationContext.getString(R.string.firestore_database_id)
        return FirebaseFirestore.getInstance(databaseId)
    }
}
