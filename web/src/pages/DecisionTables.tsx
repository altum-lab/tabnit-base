import { useState } from "react";
import type { components } from "../api/schema";
import type { PackDefinition } from "../api/client";

// 결정표 (카드 B-40, D7 10절 "규칙 워크벤치", D2 AD-568). 규칙 워크벤치와 Pack 정의 화면이 쓴다.
//
// 표는 서버가 준 격자다: 열은 조건 (대상, 속성, 비교), 행은 규칙 하나, 칸은 그 열에 견줄 값이다. 화면은 격자를 고쳐
// 서버에 통째로 보낼 뿐이다: 행을 규칙으로 푸는 것, 표에 맞는지 (조건이 같은 행, 없는 속성)는 서버가 한다.

export type DecisionTable = components["schemas"]["DecisionTable"];
type Column = DecisionTable["columns"][number];
type Row = DecisionTable["rows"][number];

const SUBJECT: Record<string, string> = { CHANGE_TARGET: "변동 대상", IMPACT_TARGET: "영향 대상", LINKED_TARGET: "이어진 대상" };
const OPERATOR: Record<string, string> = {
  EQUALS: "=",
  NOT_EQUALS: "≠",
  GREATER_THAN: ">",
  GREATER_THAN_OR_EQUAL: "≥",
  LESS_THAN: "<",
  LESS_THAN_OR_EQUAL: "≤",
  IN: "포함",
};

function columnText(column: Column): string {
  return `${SUBJECT[column.subject] ?? column.subject}${column.linkedBy ? `(${column.linkedBy})` : ""}의 ${column.attributeName} ${OPERATOR[column.operator] ?? column.operator}`;
}

// 표 하나를 그대로 보인다 (고치지 않는다).
export function DecisionTableView({ table }: { table: DecisionTable }) {
  return (
    <table aria-label={`결정표 ${table.tableNo}`} data-table-no={table.tableNo}>
      <caption>
        {table.tableNo} {table.label} — {SUBJECT[table.appliesTo] ?? table.appliesTo}: {table.targetType}.{" "}
        {table.uniqueRows ? "조건이 같은 행을 두지 않습니다." : "조건이 같은 행을 둘 수 있습니다."} 맞는 행마다 조치가 생깁니다.
      </caption>
      <thead>
        <tr>
          <th>규칙 번호</th>
          <th>이름</th>
          {table.columns.map((column, index) => (
            <th key={index}>{columnText(column)}</th>
          ))}
          <th>해야 할 일</th>
          <th>기한 (일)</th>
          <th>우선순위</th>
          <th>켜짐</th>
        </tr>
      </thead>
      <tbody>
        {table.rows.map((row) => (
          <tr key={row.ruleNo} data-rule-no={row.ruleNo}>
            <td>{row.ruleNo}</td>
            <td>{row.label}</td>
            {row.cells.map((cell, index) => (
              <td key={index}>{cell.length === 0 ? "—" : cell.join(", ")}</td>
            ))}
            <td>{row.actionText}</td>
            <td>{row.dueInDays}</td>
            <td>{row.priority}</td>
            <td>{row.enabled ? "켜짐" : "꺼짐"}</td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}

function emptyTable(definition: PackDefinition): DecisionTable {
  return {
    tableNo: "",
    label: "",
    uniqueRows: true,
    appliesTo: "IMPACT_TARGET",
    targetType: definition.entityTypes[0]?.name ?? "",
    columns: [{ subject: "IMPACT_TARGET", linkedBy: null, attributeName: definition.attributes[0]?.name ?? "", operator: "EQUALS" }],
    rows: [{ ruleNo: "", label: "", priority: 1, enabled: true, cells: [[]], actionText: "", dueInDays: 14 }],
  };
}

// 쉼표로 가른 글을 목록으로. 빈 것은 뺀다.
function listOf(text: string): string[] {
  return text
    .split(",")
    .map((item) => item.trim())
    .filter((item) => item !== "");
}

// 워크벤치의 결정표: 작업 사본의 표를 보이고, 고칠 수 있으면 격자를 고쳐 저장한다.
export function DecisionTables({
  tables,
  definition,
  editable,
  busy,
  onSave,
  onRemove,
}: {
  tables: DecisionTable[];
  definition: PackDefinition;
  editable: boolean;
  busy: boolean;
  onSave: (table: DecisionTable) => Promise<boolean>;
  onRemove: (tableNo: string) => void;
}) {
  const [editing, setEditing] = useState<DecisionTable | null>(null);
  const [existing, setExisting] = useState(false);

  const set = (patch: Partial<DecisionTable>) => editing && setEditing({ ...editing, ...patch });
  const setColumn = (index: number, patch: Partial<Column>) =>
    editing && set({ columns: editing.columns.map((column, at) => (at === index ? { ...column, ...patch } : column)) });
  const setRow = (index: number, patch: Partial<Row>) =>
    editing && set({ rows: editing.rows.map((row, at) => (at === index ? { ...row, ...patch } : row)) });

  return (
    <section aria-label="결정표" data-testid="decision-tables">
      <h3>결정표</h3>
      <p>
        <small>
          규칙을 표로 묶어 고칩니다: 열은 조건 (대상의 속성과 비교), 행은 규칙 하나, 칸은 견줄 값입니다 (비우면 그 조건이 없습니다).
          맞는 행마다 조치가 생깁니다. 표를 저장하면 행의 규칙이 작업 사본에 함께 들어갑니다.
        </small>
      </p>
      {tables.length === 0 && <p data-testid="decision-tables-empty">결정표가 없습니다.</p>}
      {tables.map((table) => (
        <div key={table.tableNo}>
          <DecisionTableView table={table} />
          {editable && (
            <p>
              <button
                type="button"
                disabled={busy}
                onClick={() => {
                  setEditing(table);
                  setExisting(true);
                }}
              >
                결정표 {table.tableNo} 고치기
              </button>{" "}
              <button type="button" disabled={busy} onClick={() => onRemove(table.tableNo)}>
                결정표 {table.tableNo} 지우기
              </button>
            </p>
          )}
        </div>
      ))}
      {editable && !editing && (
        <button
          type="button"
          disabled={busy}
          onClick={() => {
            setEditing(emptyTable(definition));
            setExisting(false);
          }}
        >
          결정표 더하기
        </button>
      )}
      {editing && (
        <form
          aria-label="결정표 고치기"
          onSubmit={async (event) => {
            event.preventDefault();
            if (await onSave(editing)) {
              setEditing(null);
            }
          }}
        >
          <p>
            <label>
              표의 번호 <input value={editing.tableNo} disabled={existing} required onChange={(e) => set({ tableNo: e.target.value })} />
            </label>{" "}
            <label>
              표의 이름 <input value={editing.label} required size={30} onChange={(e) => set({ label: e.target.value })} />
            </label>{" "}
            <label>
              <input type="checkbox" checked={editing.uniqueRows} onChange={(e) => set({ uniqueRows: e.target.checked })} /> 조건이 같은
              행을 두지 않는다
            </label>
          </p>
          <p>
            <label>
              조치의 대상{" "}
              <select value={editing.appliesTo} onChange={(e) => set({ appliesTo: e.target.value as DecisionTable["appliesTo"] })}>
                <option value="IMPACT_TARGET">영향 대상</option>
                <option value="CHANGE_TARGET">변동 대상</option>
              </select>
            </label>{" "}
            <label>
              대상의 유형{" "}
              <select value={editing.targetType} onChange={(e) => set({ targetType: e.target.value })}>
                {definition.entityTypes.map((type) => (
                  <option key={type.name} value={type.name}>
                    {type.label} ({type.name})
                  </option>
                ))}
              </select>
            </label>
          </p>
          <fieldset>
            <legend>열 (조건)</legend>
            {editing.columns.map((column, index) => (
              <p key={index} data-column={index}>
                <select aria-label={`열 ${index + 1} 의 대상`} value={column.subject} onChange={(e) => setColumn(index, { subject: e.target.value as Column["subject"], linkedBy: e.target.value === "LINKED_TARGET" ? column.linkedBy : null })}>
                  {Object.entries(SUBJECT).map(([name, label]) => (
                    <option key={name} value={name}>
                      {label}
                    </option>
                  ))}
                </select>{" "}
                {column.subject === "LINKED_TARGET" && (
                  <select aria-label={`열 ${index + 1} 의 이어진 관계 유형`} value={column.linkedBy ?? ""} onChange={(e) => setColumn(index, { linkedBy: e.target.value || null })}>
                    <option value="">관계 유형</option>
                    {definition.relationTypes.map((type) => (
                      <option key={type.name} value={type.name}>
                        {type.label} ({type.name})
                      </option>
                    ))}
                  </select>
                )}{" "}
                <select aria-label={`열 ${index + 1} 의 속성`} value={column.attributeName} onChange={(e) => setColumn(index, { attributeName: e.target.value })}>
                  {definition.attributes.map((attribute) => (
                    <option key={attribute.name} value={attribute.name}>
                      {attribute.label} ({attribute.name})
                    </option>
                  ))}
                </select>{" "}
                <select aria-label={`열 ${index + 1} 의 비교`} value={column.operator} onChange={(e) => setColumn(index, { operator: e.target.value as Column["operator"] })}>
                  {Object.entries(OPERATOR).map(([name, label]) => (
                    <option key={name} value={name}>
                      {label}
                    </option>
                  ))}
                </select>{" "}
                {editing.columns.length > 1 && (
                  <button
                    type="button"
                    onClick={() =>
                      set({
                        columns: editing.columns.filter((_, at) => at !== index),
                        rows: editing.rows.map((row) => ({ ...row, cells: row.cells.filter((_, at) => at !== index) })),
                      })
                    }
                  >
                    열 빼기
                  </button>
                )}
              </p>
            ))}
            <button
              type="button"
              onClick={() =>
                set({
                  columns: [...editing.columns, { subject: "IMPACT_TARGET", linkedBy: null, attributeName: definition.attributes[0]?.name ?? "", operator: "EQUALS" }],
                  rows: editing.rows.map((row) => ({ ...row, cells: [...row.cells, []] })),
                })
              }
            >
              열 더하기
            </button>
          </fieldset>
          <table aria-label="결정표의 행">
            <thead>
              <tr>
                <th>규칙 번호</th>
                <th>이름</th>
                {editing.columns.map((column, index) => (
                  <th key={index}>{columnText(column)}</th>
                ))}
                <th>해야 할 일</th>
                <th>기한 (일)</th>
                <th>우선순위</th>
                <th>켜짐</th>
                <th></th>
              </tr>
            </thead>
            <tbody>
              {editing.rows.map((row, index) => (
                <tr key={index} data-row={index}>
                  <td>
                    <input aria-label={`행 ${index + 1} 의 규칙 번호`} value={row.ruleNo} required size={8} onChange={(e) => setRow(index, { ruleNo: e.target.value })} />
                  </td>
                  <td>
                    <input aria-label={`행 ${index + 1} 의 이름`} value={row.label} required onChange={(e) => setRow(index, { label: e.target.value })} />
                  </td>
                  {row.cells.map((cell, at) => (
                    <td key={at}>
                      <input
                        aria-label={`행 ${index + 1} 의 열 ${at + 1} 의 값`}
                        value={cell.join(", ")}
                        size={10}
                        onChange={(e) => setRow(index, { cells: row.cells.map((one, c) => (c === at ? listOf(e.target.value) : one)) })}
                      />
                    </td>
                  ))}
                  <td>
                    <input aria-label={`행 ${index + 1} 의 해야 할 일`} value={row.actionText} required size={30} onChange={(e) => setRow(index, { actionText: e.target.value })} />
                  </td>
                  <td>
                    <input aria-label={`행 ${index + 1} 의 기한`} type="number" value={row.dueInDays} onChange={(e) => setRow(index, { dueInDays: Number(e.target.value) })} />
                  </td>
                  <td>
                    <input aria-label={`행 ${index + 1} 의 우선순위`} type="number" min={1} value={row.priority} onChange={(e) => setRow(index, { priority: Number(e.target.value) })} />
                  </td>
                  <td>
                    <input aria-label={`행 ${index + 1} 의 켜짐`} type="checkbox" checked={row.enabled} onChange={(e) => setRow(index, { enabled: e.target.checked })} />
                  </td>
                  <td>
                    {editing.rows.length > 1 && (
                      <button type="button" onClick={() => set({ rows: editing.rows.filter((_, r) => r !== index) })}>
                        행 빼기
                      </button>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
          <p>
            <button
              type="button"
              onClick={() =>
                set({
                  rows: [...editing.rows, { ruleNo: "", label: "", priority: 1, enabled: true, cells: editing.columns.map(() => []), actionText: "", dueInDays: 14 }],
                })
              }
            >
              행 더하기
            </button>{" "}
            <button type="submit" disabled={busy}>
              결정표를 작업 사본에 저장
            </button>{" "}
            <button type="button" onClick={() => setEditing(null)}>
              취소
            </button>
          </p>
        </form>
      )}
    </section>
  );
}
