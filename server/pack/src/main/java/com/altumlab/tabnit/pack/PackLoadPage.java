package com.altumlab.tabnit.pack;

import java.util.List;

/** 나눠 준 적재 이력의 한 쪽. 새것부터다. {@code total} 은 나누기 전의 수다. */
public record PackLoadPage(List<PackLoad> loads, int total) {

    public PackLoadPage {
        loads = List.copyOf(loads);
    }
}
