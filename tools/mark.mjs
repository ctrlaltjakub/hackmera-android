// Original shared pixel grid. Run from the repository root with Node 22+.
import { writeFileSync, mkdirSync } from 'node:fs'
import { deflateSync, crc32 } from 'node:zlib'
const w=66, h=28
const colors=['00000000','f7c233ff','e66d19ff','bd0463ff','432547ff','691d8cff','4c89eeff','66ff9dff','fff2c4ff','908cc7ff']
const pix=Array.from({length:h},()=>Array(w).fill(0))
function box(x,y,a,b,c,r=0) {
  for(let j=0;j<b;j++)for(let i=0;i<a;i++){
    if(Math.min(i,a-1-i)+Math.min(j,b-1-j)>=r)pix[j+y][i+x]=c
  }
}
const inDisc=(x,y,r)=>x*x+y*y < (r+.43)**2
function dot(cx,cy,r,c) {
  for(let y=-r;y<=r;y++)for(let x=-r;x<=r;x++)
    if(inDisc(x,y,r))pix[cy+y][cx+x]=c
}
// Draw directly on the camera's half-resolution grid. A single square is
// exactly 2 x 2 pixels on the LCD. No drop shadows or edge smoothing.
const glyphs={
  h:[4,4,6,5,5,5], a:[0,14,1,7,9,7], c:[0,3,4,4,4,3], k:[4,4,5,6,5,5],
  m:[0,26,21,21,21,21], e:[0,6,9,15,8,7], r:[0,5,6,4,4,4],
  1:[2,6,2,2,7], 9:[7,5,7,1,7], 5:[7,4,7,1,7]
}
function text(x,y,s,c) {
  for(const ch of s){
    const width=ch==='m'?5:'ae'.includes(ch)?4:3
    glyphs[ch].forEach((bits,j)=>{for(let i=0;i<width;i++)if(bits&(1<<(width-1-i)))pix[y+j][x+i]=c})
    x+=width+1
  }
}
// Strap loop and the two top buttons.
box(0,11,9,7,4,2);box(1,12,7,5,1,1);box(2,13,3,3,0,1)
box(13,0,9,3,4,1);box(28,1,6,2,4,1)
box(6,2,60,26,4,2);box(7,3,58,24,1,1)
// Flash, custom lettering and viewfinder.
box(9,6,7,3,4,1);box(11,7,2,1,7)
text(17,4,'hackmera',4)
box(54,4,9,6,4);box(56,5,5,4,8)
// Stripe panel and K chevron.
box(9,11,54,15,4,1)
for(let y=11;y<=25;y++){
  const band=y<18?4:y<20?6:y<22?5:y<24?3:2
  if(band!==4)box(9+(y===25?1:0),y,y===25?52:54,1,band)
  const d=Math.abs(y-18)
  box(10+d,y,3,1,1)
}
text(46,12,'1995',8)
// One dark lens housing, a flat iris and a single square glint.
const cx=36, cy=18, radius=7
dot(cx,cy,radius,4);dot(cx,cy,5,6);dot(cx,cy,4,4);dot(cx,cy,2,5)
box(cx-2,cy-2,2,2,8);box(cx+1,cy+1,1,1,7)
const paths=colors.map((color,c)=>{
  let d=''
  for(let y=0;y<h;y++)for(let x=0;x<w;){
    const from=x
    while(x<w&&pix[y][x]===c)x++
    if(x===from){x++;continue}
    d+='M'+from+' '+y+'h'+(x-from)+'v1H'+from+'z'
  }
  return c?'<path fill="#'+color.slice(0,6)+'" d="'+d+'"/>':''
}).join('\n')
mkdirSync('art',{recursive:true})
writeFileSync('art/hackmera.svg','<svg xmlns="http://www.w3.org/2000/svg" width="528" height="224" viewBox="0 0 66 28" shape-rendering="crispEdges"><title>hackmera 1995</title>\n'+paths+'\n</svg>\n')
writeFileSync('art/hackmera.pixels',pix.map(row=>row.join('')).join('\n')+'\n')
const int=n=>{let b=Buffer.alloc(4);b.writeUInt32BE(n);return b}
function chunk(kind,bytes) {
  const part=Buffer.concat([Buffer.from(kind),bytes])
  return Buffer.concat([int(bytes.length),part,int(crc32(part))])
}
function png(scale,grid=pix,{mono=false,onInk=false}={}){
  const width=grid[0].length, height=grid.length
  const lines=Array.from({length:height*scale},(_,j)=>{
    const row=Buffer.alloc(width*scale*4+1)
    for(let i=0;i<width*scale;i++){
      const y=Math.floor(j/scale)
      const x=Math.floor(i/scale)
      const color=grid[y][x]
      // Top keys need their own silhouette when the outline and background match.
      const n=onInk && y<2 && color===4?8:color
      const alpha=[0,255,255,115,0,85,215,230,255,200]
      row.writeUInt32BE(mono ? 0xffffff00+alpha[n] : parseInt(colors[n],16),1+4*i)
    }
    return row
  })
  return Buffer.concat([Buffer.from([137,80,78,71,13,10,26,10]),chunk('IHDR',Buffer.concat([int(width*scale),int(height*scale),Buffer.from([8,6,0,0,0])])),chunk('IDAT',deflateSync(Buffer.concat(lines))),chunk('IEND',Buffer.alloc(0))])
}
const dir='app/src/main/res/drawable-nodpi/'
mkdirSync(dir,{recursive:true})
writeFileSync('art/hackmera.png',png(8))
writeFileSync(dir+'hackmera.png',png(8,pix,{onInk:true}))
// Android shows the middle 72 of 108 dp. Centre the lens in a 19-pixel
// tile to keep the blue ring inside the mask. Continue the housing colour
// to the edges so square masks don't catch fragments of the stripes.
const lens=Array.from({length:19},(_,j)=>Array.from({length:19},(_,i)=>{
  const x=i-9, y=j-9
  return inDisc(x,y,radius)?pix[cy+y][cx+x]:4
}))
writeFileSync(dir+'launcher_face.png',png(32,lens))
writeFileSync(dir+'launcher_mono.png',png(32,lens,{mono:true}))

// Rear silhouette uses the same mould, turned around. The app centres a
// 30 by 15 LCD inside the 36 by 18 surround, leaving a narrow dark border.
const front=pix.map(row=>row.slice().reverse())
for(const row of pix) row.fill(0)
box(57,11,9,7,4,2);box(58,12,7,5,1,1);box(61,13,3,3,0,1)
box(44,0,9,3,4,1);box(32,1,6,2,4,1)
box(0,2,60,26,4,2);box(1,3,58,24,1,1)
box(3,5,7,5,4);box(4,6,5,3,8)
// A shade of Ink on the bezel separates the surround from the LCD's
// darkest interface colour. No tint or contrast change on the display.
colors.push('1d1020ff')
box(12,6,36,18,10,1)
// The small upper pair sit further out than the larger playback control.
box(52,5,5,5,4,1);box(52,11,5,5,4,1)
box(49,18,6,6,4,1)
for(let y=0;y<h;y++)for(let x=0;x<w;x++){
  if(!!pix[y][x]!==!!front[y][x])throw Error('Mismatched shell at '+x+','+y)
}
// The recessed icon is finer than the shell. Its square and triangle are
// drawn at the same two-to-one detail as the LCD logo's small features.
const back=pix.flatMap(row=>[0,1].map(()=>row.flatMap(c=>[c,c])))
for(let i=0;i<3;i++)for(let j=0;j<2+i*2;j++){
  back[13+i][108-i+j]=1
  back[28-i][108-i+j]=1
}
for(let y=38;y<46;y++)for(let x=100;x<108;x++){
  if(y===38 || y===45 || x===100 || x===107 ||
    ((x===102 || x===103) && y>=40 && y<=43) || ((x===104 || x===105) && y>=41 && y<=42))back[y][x]=1
}
writeFileSync('art/back.pixels',back.map(row=>row.map(n=>n.toString(16)).join('')).join('\n')+'\n')
writeFileSync('art/back.png',png(4,back))
writeFileSync(dir+'camera_back.png',png(1,back))
