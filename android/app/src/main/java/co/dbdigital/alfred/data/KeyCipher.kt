package co.dbdigital.alfred.data

interface KeyCipher {
    fun encrypt(plain: String): String
    fun decrypt(cipher: String): String
}
