// Encoded polylines (Google format): Valhalla uses precision 6, saved rides precision 5.
export function decode(str,prec=6){
  let i=0,lat=0,lng=0;const out=[],f=10**prec;
  while(i<str.length){
    let b,sh=0,r=0;do{b=str.charCodeAt(i++)-63;r|=(b&31)<<sh;sh+=5}while(b>=32);lat+=r&1?~(r>>1):r>>1;
    sh=0;r=0;do{b=str.charCodeAt(i++)-63;r|=(b&31)<<sh;sh+=5}while(b>=32);lng+=r&1?~(r>>1):r>>1;
    out.push([lat/f,lng/f]);
  }
  return out;
}

export function packLine(c,max=600){
  if(!c||c.length<2)return '';
  const step=Math.max(1,Math.ceil(c.length/max)),pts=c.filter((p,i)=>i%step===0||i===c.length-1);
  let out='',pl=0,pn=0;const e=v=>{v=v<0?~(v<<1):v<<1;let s='';while(v>=0x20){s+=String.fromCharCode((0x20|(v&0x1f))+63);v>>=5}return s+String.fromCharCode(v+63)};
  for(const [a,b] of pts){const la=Math.round(a*1e5),lo=Math.round(b*1e5);out+=e(la-pl)+e(lo-pn);pl=la;pn=lo}
  return out;
}
