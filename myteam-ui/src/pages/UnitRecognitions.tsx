import React from 'react';
import { useAuth } from '../services/auth';
import Sidebar from '../components/Sidebar';

const cardStyle = {
  background: '#fff',
  borderRadius: 10,
  boxShadow: '0 2px 8px #e0e0e0',
  padding: 40,
  marginBottom: 32,
  maxWidth: 1400,
  marginLeft: 'auto',
  marginRight: 'auto',
};

const tableStyle = {
  width: '100%',
  fontSize: '0.85rem',
  background: '#fff',
  borderRadius: 8,
  marginBottom: 24,
  borderCollapse: 'separate' as const,
  borderSpacing: 0,
  boxShadow: '0 2px 8px #e0e0e0',
};

const thStyle = {
  padding: '10px 12px',
  textAlign: 'center' as const,
  background: '#8da1bd',
  color: '#fff',
  fontWeight: 600,
  fontSize: '0.95rem',
  verticalAlign: 'middle',
  minHeight: 44,
};

const tdStyle = {
  padding: '8px 12px',
  borderBottom: '1px solid #e0e0e0',
  fontSize: '0.85rem',
  textAlign: 'center' as const,
  verticalAlign: 'middle',
};

const tableColumns = [
  { key: 'id', label: 'ID' },
  { key: 'recognitionTypeName', label: 'Type' },
  { key: 'category', label: 'Category' },
  { key: 'level', label: 'Level' },
  { key: 'awardPoints', label: 'Points' },
  { key: 'senderName', label: 'Sender' },
  { key: 'recipientName', label: 'Recipient' },
  { key: 'message', label: 'Message' },
  { key: 'sentAt', label: 'Date' },
  { key: 'approvalStatus', label: 'Status' },
];

const filterableKeys = ["recognitionTypeName", "category", "level", "approvalStatus"];
const sortableArrowKeys = ["id", "awardPoints", "sentAt"];

const UnitRecognitions: React.FC = () => {
  const { user } = useAuth();
  const [unitRecs, setUnitRecs] = React.useState<any[]>([]);
  const [sortField, setSortField] = React.useState('sentAt');
  const [sortOrder, setSortOrder] = React.useState<'asc' | 'desc'>('desc');
  const [filterField, setFilterField] = React.useState<string | null>(null);
  const [filterValue, setFilterValue] = React.useState<string | null>(null);
  const [page, setPage] = React.useState(0);
  const [pageSize, setPageSize] = React.useState(10);
  const [search, setSearch] = React.useState('');
  const filterDropdownRef = React.useRef<HTMLDivElement | null>(null);

  React.useEffect(() => {
    if (!user) return;
    fetch(`/employees?page=0&size=10000`)
      .then(res => res.json())
      .then(empRaw => {
        const employees = Array.isArray(empRaw) ? empRaw : (empRaw.content || []);
        const self = employees.find((e: any) => e.email === user.email);
        if (!self) {
          setUnitRecs([]);
          return;
        }
        const currentUnitId = self.unitId;
        const unitEmployees = employees.filter((e: any) => e.unitId === currentUnitId);
        const unitNames = unitEmployees.map((e: any) => `${e.firstName} ${e.lastName}`.trim());
        fetch(`/recognitions?page=0&size=10000`)
          .then(res => res.json())
          .then(dataRaw => {
            const data = Array.isArray(dataRaw) ? dataRaw : (dataRaw.content || []);
            setUnitRecs(data.filter((rec: any) => unitNames.includes(rec.senderName) || unitNames.includes(rec.recipientName)));
          });
      });
  }, [user]);

  React.useEffect(() => {
    if (!filterField) return;
    function handleClickOutside(event: MouseEvent) {
      if (
        filterDropdownRef.current &&
        !filterDropdownRef.current.contains(event.target as Node)
      ) {
        setFilterField(null);
      }
    }
    document.addEventListener('mousedown', handleClickOutside);
    return () => {
      document.removeEventListener('mousedown', handleClickOutside);
    };
  }, [filterField]);

  const getUniqueValues = (field: string) => {
    return Array.from(new Set(unitRecs.map(rec => rec[field] || '-'))).filter(v => v !== undefined && v !== null);
  };

  const clearAllFilters = () => {
    setFilterValue(null);
    setFilterField(null);
  };

  const handleHeaderClick = (col: any) => {
    if (filterableKeys.includes(col.key)) {
      setFilterField(col.key);
    } else if (["senderName", "recipientName", "rejectionReason", "message"].includes(col.key)) {
      return;
    } else if (sortableArrowKeys.includes(col.key)) {
      if (sortField === col.key) {
        setSortOrder(sortOrder === 'asc' ? 'desc' : 'asc');
      } else {
        setSortField(col.key);
        setSortOrder('asc');
      }
    } else {
      return;
    }
  };

  const norm = (v: any) => (typeof v === 'string' ? v.toLowerCase() : String(v ?? ''));
  const matchesSearch = (rec: any) => {
    if (!search.trim()) return true;
    const q = search.trim().toLowerCase();
    return [rec.id, rec.recognitionTypeName, rec.category, rec.level, rec.senderName, rec.recipientName, rec.message, rec.approvalStatus].some(val => norm(val).includes(q));
  };

  const getFilteredRecognitions = () => {
    let filtered = unitRecs.filter(matchesSearch);
    if (filterField && filterValue) {
      filtered = filtered.filter(rec => (rec[filterField] || '-') === filterValue);
    }
    return filtered;
  };

  const getSortedRecognitions = () => {
    return [...getFilteredRecognitions()].sort((a, b) => {
      let aVal = a[sortField];
      let bVal = b[sortField];
      if (sortField === 'sentAt') {
        aVal = a.sentAt || a.createdAt || 0;
        bVal = b.sentAt || b.createdAt || 0;
      }
      if (aVal === undefined || aVal === null) aVal = '';
      if (bVal === undefined || bVal === null) bVal = '';
      if (["id", "awardPoints", "sentAt"].includes(sortField)) {
        aVal = Number(aVal);
        bVal = Number(bVal);
      } else {
        aVal = String(aVal).toLowerCase();
        bVal = String(bVal).toLowerCase();
      }
      if (aVal < bVal) return sortOrder === 'asc' ? -1 : 1;
      if (aVal > bVal) return sortOrder === 'asc' ? 1 : -1;
      return 0;
    });
  };

  const pagedData = React.useMemo(() => {
    const data = getSortedRecognitions();
    const start = page * pageSize;
    return data.slice(start, start + pageSize);
  }, [page, pageSize, sortField, sortOrder, filterField, filterValue, search, unitRecs]);

  const totalItems = React.useMemo(() => getSortedRecognitions().length, [sortField, sortOrder, filterField, filterValue, search, unitRecs]);
  const totalPages = Math.max(1, Math.ceil(totalItems / pageSize));

  React.useEffect(() => {
    if (page >= totalPages) setPage(Math.max(0, totalPages - 1));
  }, [totalPages, page]);

  return (
    <div style={{ display: 'flex', minHeight: '100vh', background: '#f5f7fa' }}>
      <div style={{ width: 180, minWidth: 180, background: '#fff', boxShadow: '2px 0 8px #e0e0e0' }}>
        <Sidebar />
      </div>
      <div style={{ flex: 1, padding: 32 }}>
        <div style={cardStyle}>
          <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', marginTop: 8, marginBottom: 10 }}>
            <h2 style={{ margin: 0 }}>Unit Recognitions</h2>
            {/* Tip: Use the Chatbot (bottom-right) to query filters like pending/approved or by sender/recipient */}
            <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
              <input
                type="text"
                value={search}
                onChange={e => { setSearch(e.target.value); setPage(0); }}
                placeholder="Search recognitions..."
                style={{ padding: '7px 12px', fontSize: '0.8rem', borderRadius: 6, border: '1px solid #ccc', width: 240 }}
              />
              <label style={{ fontSize: '0.8rem' }}>Page Size:</label>
              <select value={pageSize} onChange={e => { setPageSize(parseInt(e.target.value, 10)); setPage(0); }} style={{ padding: 5, fontSize: '0.8rem' }}>
                {[10,20,50,100].map(size => (
                  <option key={size} value={size}>{size}</option>
                ))}
              </select>
              <span style={{ marginLeft: 12, fontSize: '0.8rem' }}>Page <b>{page + 1}</b> / <b>{Math.max(1, totalPages)}</b></span>
              <div style={{ display: 'flex', gap: 8 }}>
                <button onClick={() => setPage(p => Math.max(0, p-1))} disabled={page <= 0} style={{ padding: '6px 12px', fontSize: '0.8rem', background: '#eee', border: '1px solid #ccc', borderRadius: 6, cursor: page <= 0 ? 'not-allowed' : 'pointer' }}>Prev</button>
                <button onClick={() => setPage(p => Math.min(totalPages-1, p+1))} disabled={page + 1 >= Math.max(1, totalPages)} style={{ padding: '6px 12px', fontSize: '0.8rem', background: '#eee', border: '1px solid #ccc', borderRadius: 6, cursor: page + 1 >= Math.max(1, totalPages) ? 'not-allowed' : 'pointer' }}>Next</button>
              </div>
            </div>
          </div>
          <table style={tableStyle}>
            <thead>
              <tr>
                {tableColumns.map((col, idx) => (
                  <th
                    key={col.key}
                    style={{
                      ...thStyle,
                      borderTopLeftRadius: idx === 0 ? 8 : 0,
                      borderTopRightRadius: idx === tableColumns.length - 1 ? 8 : 0,
                    }}
                    onClick={() => handleHeaderClick(col)}
                  >
                    {col.label}
                    {filterableKeys.includes(col.key) && (
                      <span style={{ color: '#000000', marginLeft: 6, fontSize: '1rem', verticalAlign: 'middle' }}>●</span>
                    )}
                    {sortableArrowKeys.includes(col.key) && (
                      <span style={{ marginLeft: 4, color: sortField === col.key ? '#bbb' : '#050505', fontWeight: 700, fontSize: '1rem', cursor: 'pointer' }}>
                        {sortField === col.key ? (sortOrder === 'asc' ? '▲' : '▼') : '▲▼'}
                      </span>
                    )}
                    {filterField === col.key && filterableKeys.includes(col.key) && (
                      <div ref={filterDropdownRef} style={{ position: 'absolute', top: '100%', left: 0, background: '#fff', border: '1px solid #ccc', borderRadius: 8, zIndex: 1000, minWidth: 160, boxShadow: '0 2px 16px #b0b0b0', padding: 10 }}>
                        <div style={{ marginBottom: 4, fontWeight: 600, fontSize: '0.9rem', textAlign: 'center' }}>Filter {col.label}</div>
                        <div style={{ maxHeight: 180, overflowY: 'auto' }}>
                          {getUniqueValues(col.key).map(val => (
                            <div key={val} style={{ padding: '6px 10px', cursor: 'pointer', background: filterValue === val ? '#e0e0e0' : '#fff', borderRadius: 6, marginBottom: 2, fontSize: '0.85rem', textAlign: 'center' }}
                              onClick={() => { setFilterValue(val); setFilterField(null); }}>
                              {val}
                            </div>
                          ))}
                        </div>
                        <div style={{ marginTop: 6 }}>
                          <button onClick={clearAllFilters} style={{ fontSize: '0.8rem', padding: '3px 8px', borderRadius: 6, border: '1px solid #888', background: '#f5f7fa', cursor: 'pointer' }}>Clear Filters</button>
                        </div>
                      </div>
                    )}
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {pagedData.length === 0 ? (
                <tr><td colSpan={tableColumns.length} style={tdStyle}>No unit recognitions found.</td></tr>
              ) : (
                pagedData.map((rec, i) => (
                  <tr key={i}>
                    <td style={tdStyle}>{rec.id}</td>
                    <td style={tdStyle}>{rec.recognitionTypeName || '-'}</td>
                    <td style={tdStyle}>{rec.category || '-'}</td>
                    <td style={tdStyle}>{rec.level || '-'}</td>
                    <td style={tdStyle}>{rec.awardPoints || '-'}</td>
                    <td style={tdStyle}>{rec.senderName || '-'}</td>
                    <td style={tdStyle}>{rec.recipientName || '-'}</td>
                    <td style={tdStyle}>{rec.message || '-'}</td>
                    <td style={tdStyle}>{rec.sentAt ? new Date(rec.sentAt * 1000).toLocaleDateString() : '-'}</td>
                    <td style={tdStyle}>{rec.approvalStatus || '-'}</td>
                  </tr>
                ))
              )}
            </tbody>
          </table>
        </div>
      </div>
    </div>
  );
};

export default UnitRecognitions;
