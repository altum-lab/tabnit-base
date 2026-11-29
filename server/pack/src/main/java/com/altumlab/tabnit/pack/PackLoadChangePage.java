package com.altumlab.tabnit.pack;

import java.util.List;

/** 적재 하나에서 바뀐 것을 나눠 준 한 쪽. {@code total} 은 나누기 전의 수다. */
public record PackLoadChangePage(List<PackLoadChange> changes, int total) {

    public PackLoadChangePage {
        changes = List.copyOf(changes);
    }
}
