// Text formatting for the page (NZ English, kilometres).
export function fmtDist(m){return (m/1000).toLocaleString('en-NZ',{maximumFractionDigits:m<10000?1:0})+' km'}

export function fmtTime(s){const h=Math.floor(s/3600),m=Math.round(s%3600/60);return h?`${h}h ${String(m).padStart(2,'0')}m`:`${m} min`}

export const esc=s=>String(s).replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));

export const fmtLL=w=>`${w.lat.toFixed(4)}, ${w.lng.toFixed(4)}`;
