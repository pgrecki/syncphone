// Ożywia przełączniki w makietach: wstawia wartości {{a.b}} i odświeża je po kliknięciu.
class DCLogic { setState(s) { Object.assign(this.state, s); this.draw(); } }
function uruchom(Component) {
  const c = new Component(), slots = [], re = /\{\{\s*([\w.]+)\s*\}\}/g;
  const read = (v, path) => path.split('.').reduce((o, k) => o?.[k], v);
  for (const el of document.querySelectorAll('x-dc *')) {
    for (const a of [...el.attributes]) if (a.value.includes('{{')) {
      const text = a.value;
      if (a.name.startsWith('on')) { el.removeAttribute(a.name); el.addEventListener(a.name.slice(2), () => read(c.renderVals(), [...text.matchAll(re)][0][1])()); }
      else slots.push(v => el.setAttribute(a.name, text.replace(re, (_, p) => read(v, p))));
    }
    for (const n of el.childNodes) if (n.nodeType === 3 && n.data.includes('{{')) { const text = n.data; slots.push(v => { n.data = text.replace(re, (_, p) => read(v, p)); }); }
  }
  c.draw = () => { const v = c.renderVals(); slots.forEach(f => f(v)); };
  c.draw();
}
