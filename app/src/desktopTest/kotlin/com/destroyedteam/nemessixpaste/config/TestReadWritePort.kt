package com.destroyedteam.nemessixpaste.config

class TestReadWritePort : ReadWriteConfig<Int> {

    var port: Int = 0

    override fun getValue(): Int = port

    override fun setValue(value: Int) {
        port = value
    }
}
