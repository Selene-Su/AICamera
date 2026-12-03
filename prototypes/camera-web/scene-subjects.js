'use strict';

// Outlines are traced in the 1086 × 1448 source photographs, before camera transforms.
const TERRACE_PERSON = {x:.62,y:.56,w:.25,h:.68,kind:'person',name:'人物'};
const COFFEE_CUP = {x:.7,y:.65,w:.49,h:.31,kind:'object',name:'咖啡杯'};

const TERRACE_SUBJECTS = [
  {
    subject:TERRACE_PERSON,
    outline:[
      [675,374],[710,381],[730,401],[741,452],[762,483],[738,501],[720,508],
      [726,516],[780,533],[799,554],[806,601],[805,699],[808,793],[801,874],
      [786,903],[784,1102],[779,1209],[762,1241],[752,1264],[702,1266],
      [687,1242],[676,1244],[667,1262],[622,1267],[611,1235],[585,1231],
      [570,1190],[574,906],[570,881],[555,864],[559,751],[567,668],[571,581],
      [581,548],[596,533],[652,513],[656,504],[636,509],[617,498],[630,470],
      [635,415],[650,388]
    ]
  },
  {
    subject:{x:.22,y:.36,w:.30,h:.17,kind:'object',name:'绿植'},
    outline:[
      [71,501],[106,474],[150,471],[192,489],[212,454],[274,406],[304,399],
      [354,420],[324,463],[346,465],[322,506],[292,549],[334,562],[390,544],
      [365,582],[403,602],[359,621],[347,644],[153,644],[127,603],[126,560],
      [158,535],[132,515]
    ]
  }
];

const TABLE_SUBJECTS = [
  {
    subject:COFFEE_CUP,
    outline:[
      [586,790],[591,774],[617,760],[685,749],[772,746],[841,754],[891,767],
      [909,784],[911,822],[944,816],[976,819],[1005,838],[1018,866],[1019,895],
      [1004,930],[976,956],[998,975],[1011,1006],[1003,1030],[969,1052],
      [881,1093],[831,1111],[744,1115],[648,1102],[558,1064],[511,1032],
      [489,995],[493,966],[517,944],[564,922],[596,914]
    ],
    hole:[[905,869],[929,849],[951,843],[975,850],[988,867],[994,887],[981,914],[947,940],[891,959]]
  },
  {
    subject:{x:.53,y:.55,w:.49,h:.13,kind:'object',name:'书本'},
    outline:[
      [313,766],[325,748],[458,697],[848,728],[839,754],[817,774],
      [793,840],[591,875],[337,882],[330,819],[315,813]
    ]
  }
];

function insideSubjectOutline(points,x,y){
  let inside=false;
  for(let i=0,j=points.length-1;i<points.length;j=i++){
    const [ax,ay]=points[j], [bx,by]=points[i];
    if((ay>y)!==(by>y) && x<ax+(y-ay)*(bx-ax)/(by-ay))inside=!inside;
  }
  return inside;
}

function sceneSubjectAt(sceneKey,point){
  if(!Number.isFinite(point?.x)||!Number.isFinite(point?.y))return null;
  const subjects=sceneKey==='still'?TABLE_SUBJECTS:
    sceneKey==='person'||sceneKey==='multi'?TERRACE_SUBJECTS:[];
  const x=point.x*1086,y=point.y*1448;
  for(const {subject,outline,hole} of subjects){
    if(insideSubjectOutline(outline,x,y) && !(hole&&insideSubjectOutline(hole,x,y))){
      return {...subject};
    }
  }
  return null;
}
