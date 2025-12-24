import React from 'react';
import { sendChatMessage, getChatHistory } from '../services/chatbot';
import { useAuth } from '../services/auth';
import SmartToyIcon from '@mui/icons-material/SmartToy';
import { useNavigate } from 'react-router-dom';
import ReactMarkdown from 'react-markdown';

const containerStyle: React.CSSProperties = {
  position: 'fixed',
  right: 20,
  bottom: 20,
  width: 320,
  maxHeight: 480,
  boxShadow: '0 2px 12px rgba(0,0,0,0.2)',
  borderRadius: 12,
  background: '#fff',
  overflow: 'hidden',
  zIndex: 1000,
};

const headerStyle: React.CSSProperties = {
  background: '#2f6db2', color: '#fff', padding: '10px 12px', fontWeight: 600, display: 'flex', alignItems: 'center', justifyContent: 'space-between'
};

const messagesStyle: React.CSSProperties = {
  padding: 10,
  height: 320,
  overflowY: 'auto'
};

const inputBarStyle: React.CSSProperties = {
  display: 'flex', gap: 8, padding: 10, borderTop: '1px solid #e0e0e0'
};

const bubbleUser: React.CSSProperties = {
  background: '#e8f0fe', padding: '8px 10px', borderRadius: 8, margin: '6px 0', alignSelf: 'flex-end'
};

const bubbleBot: React.CSSProperties = {
  background: '#f5f5f5', padding: '8px 10px', borderRadius: 8, margin: '6px 0', alignSelf: 'flex-start'
};

const timestampStyle: React.CSSProperties = { fontSize: '0.7rem', color: '#777', marginTop: 4 };

const fabStyle: React.CSSProperties = {
  position: 'fixed',
  right: 20,
  bottom: 20,
  width: 56,
  height: 56,
  borderRadius: '50%',
  background: '#2f6db2',
  color: '#fff',
  boxShadow: '0 4px 12px rgba(0,0,0,0.25)',
  border: 'none',
  display: 'flex',
  alignItems: 'center',
  justifyContent: 'center',
  cursor: 'pointer',
  zIndex: 1000
};

const badgeStyle: React.CSSProperties = {
  position: 'absolute',
  top: -4,
  right: -4,
  minWidth: 18,
  height: 18,
  padding: '0 5px',
  borderRadius: 9,
  background: '#e53935',
  color: '#fff',
  fontSize: 12,
  lineHeight: '18px',
  textAlign: 'center',
  boxShadow: '0 1px 4px rgba(0,0,0,0.2)'
};

const ChatbotWidget: React.FC = () => {
  const { user } = useAuth();
  const navigate = useNavigate();
  const isAuthed = !!(user && (user as any).isAuthenticated);
  const [open, setOpen] = React.useState(true);
  const [unread, setUnread] = React.useState(0);
  const [messages, setMessages] = React.useState<{ role: 'user'|'bot'; text: string; at?: string }[]>([]);
  const [text, setText] = React.useState('');
  const [loading, setLoading] = React.useState(false);
  const [lastItems, setLastItems] = React.useState<any[]>([]);
  const [lastItemsType, setLastItemsType] = React.useState<'recognition'|'employee'|'unknown'>('unknown');
  const [theme, setTheme] = React.useState<'light'|'dark'>(localStorage.getItem('chatbotTheme') as 'light'|'dark' || 'light');
  const scrollerRef = React.useRef<HTMLDivElement | null>(null);
  const inputRef = React.useRef<HTMLInputElement | null>(null);

  const themeVars = theme === 'dark' ? {
    '--cb-bg': '#23272f',
    '--cb-header': '#1a2233',
    '--cb-text': '#fff',
    '--cb-bot': '#2f6db2',
    '--cb-user': '#4caf50',
    '--cb-border': '#444',
    '--cb-input': '#333',
    '--cb-avatar-bg': '#2f6db2',
    '--cb-avatar-user': '#4caf50',
  } : {
    '--cb-bg': '#fff',
    '--cb-header': '#2f6db2',
    '--cb-text': '#222',
    '--cb-bot': '#2f6db2',
    '--cb-user': '#4caf50',
    '--cb-border': '#e0e0e0',
    '--cb-input': '#fff',
    '--cb-avatar-bg': '#2f6db2',
    '--cb-avatar-user': '#4caf50',
  };

  // Load persisted open state
  React.useEffect(() => {
    try {
      const saved = localStorage.getItem('chatbotOpen');
      if (saved === 'false') setOpen(false);
    } catch {}
  }, []);

  // Persist open state and reset unread when opened
  React.useEffect(() => {
    try { localStorage.setItem('chatbotOpen', String(open)); } catch {}
    if (open) setUnread(0);
    // Focus input when opened
    if (open) setTimeout(() => inputRef.current?.focus(), 0);
  }, [open]);

  React.useEffect(() => {
    if (!user || !user.isAuthenticated) return;
    getChatHistory().then(h => {
      setMessages(h.map((m: any) => ({ role: m.role, text: m.text, at: m.at })));
      setTimeout(() => scrollerRef.current?.scrollTo({ top: scrollerRef.current.scrollHeight, behavior: 'smooth' }), 50);
    }).catch(() => {});
  }, [user?.email]);

  React.useEffect(() => {
    setTimeout(() => scrollerRef.current?.scrollTo({ top: scrollerRef.current.scrollHeight, behavior: 'smooth' }), 30);
  }, [messages.length]);

  // Close on ESC when open
  React.useEffect(() => {
    if (!open) return;
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') setOpen(false); };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [open]);

  // Persist chat history and input
  React.useEffect(() => {
    try { localStorage.setItem('chatbotHistory', JSON.stringify(messages)); } catch {}
  }, [messages]);
  React.useEffect(() => {
    try { localStorage.setItem('chatbotInput', text); } catch {}
  }, [text]);
  React.useEffect(() => {
    try {
      const hist = localStorage.getItem('chatbotHistory');
      if (hist) setMessages(JSON.parse(hist));
      const txt = localStorage.getItem('chatbotInput');
      if (txt) setText(txt);
    } catch {}
  }, []);

  const send = async () => {
    const q = text.trim();
    if (!q) return;
    const now = new Date().toISOString();
    setMessages(prev => [...prev, { role: 'user', text: q, at: now }]);
    setText('');
    setLoading(true);
    try {
      const resp = await sendChatMessage(q);
      const reply = resp.reply || 'Done.';
      const items = Array.isArray(resp.items) ? resp.items : [];
      const botNow = new Date().toISOString();
      setMessages(prev => [...prev, { role: 'bot', text: reply, at: botNow }]);
      if (!open) setUnread(u => Math.min(99, u + 1));
      // Determine item type and store for structured rendering
      if (items.length > 0) {
        const first = items[0] || {};
        const isRecognition = !!(first.sentAt || first.awardPoints !== undefined || first.approvalStatus || first.typeName || first.recognitionTypeName);
        const isEmployee = !!(first.email || first.firstName || first.role) && !isRecognition;
        setLastItems(items);
        setLastItemsType(isRecognition ? 'recognition' : (isEmployee ? 'employee' : 'unknown'));
        if (!open) setUnread(u => Math.min(99, u + 1));
      } else {
        setLastItems([]);
        setLastItemsType('unknown');
      }
    } catch (e) {
      const botErrNow = new Date().toISOString();
      setMessages(prev => [...prev, { role: 'bot', text: 'Sorry, the chatbot is unavailable right now.', at: botErrNow }]);
      if (!open) setUnread(u => Math.min(99, u + 1));
      setLastItems([]);
      setLastItemsType('unknown');
    } finally {
      setLoading(false);
    }
  };

  const clearLocal = () => {
    setMessages([]);
  };

  // Loading animation
  const LoadingSpinner = () => (
    <div style={{ display: 'flex', alignItems: 'center', gap: 8, color: themeVars['--cb-bot'], fontSize: 16 }}>
      <svg width="20" height="20" viewBox="0 0 50 50"><circle cx="25" cy="25" r="20" fill="none" stroke={themeVars['--cb-bot']} strokeWidth="5" strokeDasharray="31.4 31.4" strokeLinecap="round"><animateTransform attributeName="transform" type="rotate" from="0 25 25" to="360 25 25" dur="1s" repeatCount="indefinite"/></circle></svg>
      <span>Thinking…</span>
    </div>
  );

  // Determine layout mode and dynamic sizes based on results
  const layoutMode = React.useMemo<'table'|'list'>(() => {
    if (lastItemsType === 'unknown' || lastItems.length === 0) return 'list';
    return (lastItems.length >= 3) ? 'table' : 'list';
  }, [lastItemsType, lastItems.length]);

  // Responsive container style
  const containerStyleDynamic: React.CSSProperties = React.useMemo(() => {
    const rows = lastItems.length;
    const base = { ...containerStyle } as React.CSSProperties;
    base.width = layoutMode === 'table' ? 420 : 320;
    try {
      const viewportMax = Math.round((window?.innerHeight || 800) * 0.8);
      const tableExtra = rows > 0 ? Math.min(rows * 38, 320) : 0; // approx row height
      base.maxHeight = layoutMode === 'table' ? Math.min(520 + tableExtra, viewportMax) : 480;
      // Mobile: full width/height
      if (window.innerWidth < 600) {
        base.width = '100vw';
        base.right = 0;
        base.left = 0;
        base.bottom = 0;
        base.top = 0;
        base.maxHeight = '100vh';
        base.borderRadius = 0;
      }
    } catch {
      base.maxHeight = layoutMode === 'table' ? 680 : 480;
    }
    return base;
  }, [layoutMode, lastItems.length]);

  const messagesStyleDynamic: React.CSSProperties = React.useMemo(() => {
    const s = { ...messagesStyle } as React.CSSProperties;
    s.minHeight = (layoutMode === 'table' && lastItems.length > 0) ? 180 : 320;
    return s;
  }, [layoutMode, lastItems.length]);

  // Table rendering helpers
  const tableWrap: React.CSSProperties = { borderTop: '1px solid #eee', maxHeight: 320, overflowY: 'auto' };
  const tableStyle: React.CSSProperties = { width: '100%', borderCollapse: 'collapse', fontSize: 12 };
  const thtd: React.CSSProperties = { borderBottom: '1px solid #e5e5e5', padding: '6px 8px', textAlign: 'left' };
  const headerCell: React.CSSProperties = { ...thtd, fontWeight: 600, background: '#f7f9fc', position: 'sticky' as const, top: 0, zIndex: 1 };

  const renderTable = () => {
    if (!lastItems || lastItems.length === 0) return null;
    const items = lastItems;
    if (lastItemsType === 'recognition') {
      return (
        <div style={tableWrap}>
          <table style={tableStyle}>
            <thead>
              <tr>
                <th style={headerCell}>ID</th>
                <th style={headerCell}>Type</th>
                <th style={headerCell}>Level</th>
                <th style={headerCell}>Status</th>
                <th style={headerCell}>Points</th>
                <th style={headerCell}>From</th>
                <th style={headerCell}>To</th>
                <th style={headerCell}>Date</th>
              </tr>
            </thead>
            <tbody>
              {items.map((it, idx) => (
                <tr key={idx}>
                  <td style={thtd}>{it.id ?? '-'}</td>
                  <td style={thtd}>{it.typeName || it.recognitionTypeName || '-'}</td>
                  <td style={thtd}>{it.level || '-'}</td>
                  <td style={thtd}>{it.approvalStatus || it.status || '-'}</td>
                  <td style={thtd}>{it.awardPoints ?? 0}</td>
                  <td style={thtd}>{it.senderName || '-'}</td>
                  <td style={thtd}>{it.recipientName || '-'}</td>
                  <td style={thtd}>{it.sentAt ? new Date(it.sentAt).toLocaleString() : '-'}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      );
    }
    if (lastItemsType === 'employee') {
      return (
        <div style={tableWrap}>
          <table style={tableStyle}>
            <thead>
              <tr>
                <th style={headerCell}>ID</th>
                <th style={headerCell}>Name</th>
                <th style={headerCell}>Role</th>
                <th style={headerCell}>Email</th>
                <th style={headerCell}>Unit</th>
                <th style={headerCell}>Manager</th>
                <th style={headerCell}>Joined</th>
              </tr>
            </thead>
            <tbody>
              {items.map((it, idx) => (
                <tr key={idx}>
                  <td style={thtd}>{it.id ?? '-'}</td>
                  <td style={thtd}>{[it.firstName, it.lastName].filter(Boolean).join(' ') || it.name || '-'}</td>
                  <td style={thtd}>{it.role || '-'}</td>
                  <td style={thtd}>{it.email || '-'}</td>
                  <td style={thtd}>{it.unitId ?? '-'}</td>
                  <td style={thtd}>{it.managerId ?? '-'}</td>
                  <td style={thtd}>{it.joiningDate || '-'}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      );
    }
    return null;
  };

  const renderResults = () => {
    if (!lastItems || lastItems.length === 0) return null;
    const items = lastItems;
    const total = lastItems.length;
    const header = lastItemsType === 'recognition' ? 'Recognitions' : (lastItemsType === 'employee' ? 'Employees' : 'Results');
    return (
      <div style={{ padding: '8px 10px', borderTop: '1px solid #eee' }}>
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 6 }}>
          <div style={{ fontWeight: 600 }}>{header} ({total})</div>
          <div style={{ display: 'flex', gap: 8 }}>
            {lastItemsType === 'recognition' && (
              <button style={{ padding: '6px 10px', borderRadius: 8, background: '#2f6db2', color: '#fff', border: 'none', cursor: 'pointer' }} onClick={() => navigate('/recognitions')}>View all</button>
            )}
            {lastItemsType === 'employee' && (
              <button style={{ padding: '6px 10px', borderRadius: 8, background: '#2f6db2', color: '#fff', border: 'none', cursor: 'pointer' }} onClick={() => navigate('/employees')}>View all</button>
            )}
          </div>
        </div>
        {layoutMode === 'table' ? (
          renderTable()
        ) : (
          <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
            {items.map((it, idx) => (
              lastItemsType === 'recognition' ? (
                <div key={idx} style={{ border: '1px solid #e5e5e5', borderRadius: 8, padding: '10px 12px', background: '#fafafa' }}>
                  <div style={{ fontWeight: 600 }}>{it.typeName || it.recognitionTypeName || 'Recognition'} <span style={{ display: 'inline-block', padding: '2px 8px', borderRadius: 12, fontSize: 12, border: '1px solid #ddd', background: '#fff', marginLeft: 8 }}>{(it.level || '-')}</span></div>
                  <div style={{ marginTop: 4 }}>{it.message || '-'}</div>
                  <div style={{ marginTop: 6 }}>
                    <span style={{ color: '#666', fontSize: 12 }}>From: {it.senderName || '-'}</span> • <span style={{ color: '#666', fontSize: 12 }}>To: {it.recipientName || '-'}</span>
                  </div>
                  <div style={{ marginTop: 6 }}>
                    <span style={{ display: 'inline-block', padding: '2px 8px', borderRadius: 12, fontSize: 12, border: '1px solid #ddd', background: '#fff' }}>{(it.approvalStatus || it.status || '-')}</span>
                    <span style={{ display: 'inline-block', padding: '2px 8px', borderRadius: 12, fontSize: 12, border: '1px solid #ddd', background: '#fff', marginLeft: 8 }}>{(it.awardPoints ?? 0)} pts</span>
                    {it.sentAt && <span style={{ display: 'inline-block', padding: '2px 8px', borderRadius: 12, fontSize: 12, border: '1px solid #ddd', background: '#fff', marginLeft: 8 }}>{new Date(it.sentAt).toLocaleString()}</span>}
                  </div>
                </div>
              ) : lastItemsType === 'employee' ? (
                <div key={idx} style={{ border: '1px solid #e5e5e5', borderRadius: 8, padding: '10px 12px', background: '#fafafa' }}>
                  <div style={{ fontWeight: 600 }}>{[it.firstName, it.lastName].filter(Boolean).join(' ') || it.name || 'Employee'} <span style={{ display: 'inline-block', padding: '2px 8px', borderRadius: 12, fontSize: 12, border: '1px solid #ddd', background: '#fff', marginLeft: 8 }}>{it.role || '-'}</span></div>
                  <div style={{ marginTop: 4 }}>{it.email || '-'}</div>
                  <div style={{ marginTop: 6 }}>
                    <span style={{ color: '#666', fontSize: 12 }}>Unit: {it.unitId ?? '-'}</span> • <span style={{ color: '#666', fontSize: 12 }}>Manager: {it.managerId ?? '-'}</span>
                  </div>
                  {it.joiningDate && <div style={{ marginTop: 6 }}><span style={{ display: 'inline-block', padding: '2px 8px', borderRadius: 12, fontSize: 12, border: '1px solid #ddd', background: '#fff' }}>{it.joiningDate}</span></div>}
                </div>
              ) : (
                <div key={idx} style={{ border: '1px solid #e5e5e5', borderRadius: 8, padding: '10px 12px', background: '#fafafa' }}>{JSON.stringify(it)}</div>
              )
            ))}
          </div>
        )}
      </div>
    );
  };

  // Perform the auth check here, after all hooks and memos are declared, to keep hook order stable
  if (!isAuthed) return null;

  // Minimized state -> floating icon button with unread badge
  if (!open) {
    return (
      <button style={{ ...fabStyle, position: 'fixed' as const }} onClick={() => setOpen(true)} aria-label="Open chatbot" title="Open chatbot">
        <div style={{ position: 'relative' }}>
          <SmartToyIcon />
          {unread > 0 && <span style={badgeStyle}>{unread > 99 ? '99+' : unread}</span>}
        </div>
      </button>
    );
  }

  const botAvatar = (
    <div style={{ display: 'flex', flexDirection: 'column', alignItems: 'flex-start' }}>
      <div style={{ width: 32, height: 32, borderRadius: '50%', background: '#2f6db2', overflow: 'hidden' }}>
        <svg viewBox="0 0 24 24" style={{ width: '100%', height: '100%', fill: 'none', stroke: '#fff', strokeWidth: 2 }}><path d="M12 14v4m0 0H8v-4m4 4h4v-4m-4 4V10m0 0H8V6h8v4"/></svg>
      </div>
    </div>
  );

  const userAvatar = (
    <div style={{ display: 'flex', flexDirection: 'column', alignItems: 'flex-end' }}>
      <div style={{ width: 32, height: 32, borderRadius: '50%', background: '#4caf50', overflow: 'hidden' }}>
        <svg viewBox="0 0 24 24" style={{ width: '100%', height: '100%', fill: 'none', stroke: '#fff', strokeWidth: 2 }}><path d="M12 14v4m0 0h4v-4m-4 4H8v-4m4-4V6h4v4m-4 4H8v4h8v-4"/></svg>
      </div>
    </div>
  );

  return (
    <div style={{ ...containerStyleDynamic, ...themeVars }}>
      <div style={{ ...headerStyle, background: themeVars['--cb-header'], color: themeVars['--cb-text'] }}>
        <div>Chatbot</div>
        <div style={{ display: 'flex', gap: 8 }}>
          <button onClick={() => setTheme(theme === 'dark' ? 'light' : 'dark')} aria-label="Toggle theme" title="Toggle theme" style={{ background: 'transparent', border: 'none', color: 'inherit', cursor: 'pointer' }}>{theme === 'dark' ? '🌙' : '☀️'}</button>
          <button onClick={() => setOpen(false)} aria-label="Minimize chatbot" title="Minimize" style={{ background: 'transparent', border: 'none', color: 'inherit', cursor: 'pointer' }}>–</button>
        </div>
      </div>
      <div>
        <div ref={scrollerRef} style={messagesStyleDynamic}>
          <div style={{ display: 'flex', flexDirection: 'column', gap: 0 }}>
            {groupMessages(messages).map((g, idx) => (
              <div key={idx} style={{ display: 'flex', alignItems: 'flex-start', gap: 8, margin: '8px 0' }}>
                {g.role === 'bot' ? botAvatar : userAvatar}
                <div style={{ display: 'flex', flexDirection: 'column', alignItems: g.role === 'bot' ? 'flex-start' : 'flex-end' }}>
                  {g.messages.map((m, i) => (
                    <div key={i} style={g.role === 'user' ? bubbleUser : bubbleBot}>
                      <ReactMarkdown>{m.text}</ReactMarkdown>
                    </div>
                  ))}
                  <div style={timestampStyle}>{g.at ? new Date(g.at).toLocaleString() : ''}</div>
                </div>
              </div>
            ))}
            {loading && (
              <div style={{ display: 'flex', alignItems: 'center', gap: 8, margin: '8px 0' }}>{botAvatar}<LoadingSpinner /></div>
            )}
          </div>
        </div>
        {renderResults()}
        <div style={{ position: 'sticky', bottom: 0, background: themeVars['--cb-bg'], zIndex: 2 }}>
          <div style={inputBarStyle}>
            <input
              ref={inputRef}
              type="text"
              placeholder="Ask: Show all pending recognitions or list all the employees…"
              value={text}
              onChange={e => setText(e.target.value)}
              onKeyDown={e => {
                if (e.key === 'Enter' && (e.ctrlKey || (e as any).metaKey)) { e.preventDefault(); send(); return; }
                if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); send(); }
                if (e.key === 'Escape') { setOpen(false); }
              }}
              style={{ flex: 1, padding: '8px 10px', border: `1px solid ${themeVars['--cb-border']}`, borderRadius: 8, background: themeVars['--cb-input'], color: themeVars['--cb-text'] }}
              aria-label="Chat message"
              autoFocus
            />
            <button onClick={send} disabled={loading} style={{ padding: '8px 12px', borderRadius: 8, background: themeVars['--cb-bot'], color: '#fff', border: 'none' }}>Send</button>
            <button onClick={clearLocal} disabled={loading} style={{ padding: '8px 12px', borderRadius: 8, background: '#888', color: '#fff', border: 'none' }}>Clear</button>
          </div>
        </div>
      </div>
    </div>
  );
};

export default ChatbotWidget;

// 7. Group messages by sender
function groupMessages(msgs: Array<{ role: string; text: string; at?: string }>) {
  if (!msgs.length) return [];
  const groups = [];
  let last = null;
  for (const m of msgs) {
    if (!last || last.role !== m.role) {
      last = { role: m.role, messages: [m], at: m.at };
      groups.push(last);
    } else {
      last.messages.push(m);
      last.at = m.at;
    }
  }
  return groups;
}
