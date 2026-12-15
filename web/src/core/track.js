// Riding stats from a recorded GPS track.
import { havA } from './geo.js';

export function trackStats(raw){
  const st={};const tt=raw.filter(p=>p[3]!=null&&!isNaN(p[3]));
  if(tt.length>1){
    st.elapsed=(tt[tt.length-1][3]-tt[0][3])/1000;let moving=0,mdist=0,max=0,j=0;
    for(let i=1;i<tt.length;i++){const dt=(tt[i][3]-tt[i-1][3])/1000,d=havA(tt[i-1],tt[i]);
      if(dt>0&&d/dt>1){moving+=dt;mdist+=d}
      while(j<i&&(tt[i][3]-tt[j][3])/1000>10)j++; // top speed over at least ~10 seconds, so GPS jumps don't count
      let span=0;for(let k=j+1;k<=i;k++)span+=havA(tt[k-1],tt[k]);const sdt=(tt[i][3]-tt[j][3])/1000;
      if(sdt>=8){const v=span/sdt*3.6;if(v>max&&v<300)max=v}}
    if(moving){st.moving=moving;st.avg=mdist/moving*3.6}if(max)st.max=max;
  }
  const ee=raw.map(p=>p[2]).filter(v=>v!=null&&isFinite(v));
  if(ee.length>1){let up=0,base=ee[0];for(const v of ee){if(v-base>3){up+=v-base;base=v}else if(v<base)base=v}st.climb=up}
  return st;
}
