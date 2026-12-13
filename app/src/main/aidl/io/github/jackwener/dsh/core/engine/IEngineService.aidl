package io.github.jackwener.dsh.core.engine;

interface IEngineService {
    ParcelFileDescriptor[] start(in Bundle env);
    boolean isRunning();
}
