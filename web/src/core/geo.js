// Distances and route shape. Points are {lat,lng} for hav, [lat,lng] arrays for the rest.
export function hav(a,b){const R=6371e3,r=Math.PI/180,dLa=(b.lat-a.lat)*r,dLo=(b.lng-a.lng)*r;const x=Math.sin(dLa/2)**2+Math.cos(a.lat*r)*Math.cos(b.lat*r)*Math.sin(dLo/2)**2;return 2*R*Math.asin(Math.sqrt(x))}

export function havA(a,b){const R=6371e3,t=Math.PI/180,dl=(b[0]-a[0])*t,dn=(b[1]-a[1])*t;
  return 2*R*Math.asin(Math.sqrt(Math.sin(dl/2)**2+Math.cos(a[0]*t)*Math.cos(b[0]*t)*Math.sin(dn/2)**2))}

export function curviness(coords){
  if(coords.length<3)return 0;let turn=0,dist=0;
  const P=c=>({lat:c[0],lng:c[1]});
  const brg=(a,b)=>{const r=Math.PI/180,y=Math.sin((b[1]-a[1])*r)*Math.cos(b[0]*r),x=Math.cos(a[0]*r)*Math.sin(b[0]*r)-Math.sin(a[0]*r)*Math.cos(b[0]*r)*Math.cos((b[1]-a[1])*r);return Math.atan2(y,x)/r};
  let prev=null;
  for(let i=1;i<coords.length;i++){
    const d=hav(P(coords[i-1]),P(coords[i]));dist+=d;if(d<5)continue;
    const b=brg(coords[i-1],coords[i]);
    if(prev!=null){let t=Math.abs(b-prev);if(t>180)t=360-t;if(t<150)turn+=t}
    prev=b;
  }
  return dist?turn/(dist/1000):0;
}

export function spurLen(inc,out){ // metres of the incoming leg that the next leg rides back over
  let k=0,m=0;
  while(k+1<inc.length&&k+1<out.length&&havA(inc[inc.length-2-k],out[k+1])<30){m+=havA(inc[inc.length-2-k],inc[inc.length-1-k]);k++}
  return m;
}

export function backFrom(c,d){let acc=0;for(let i=c.length-1;i>0;i--){acc+=havA(c[i],c[i-1]);if(acc>=d)return c[i-1]}return c[0]}
