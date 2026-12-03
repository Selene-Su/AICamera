import { mkdir, writeFile } from 'node:fs/promises'
import path from 'node:path'
import { pathToFileURL } from 'node:url'
import ts from 'typescript'
import { build } from 'vite'

// Used both by the repository packager and by the unpacked source distribution.
export async function bundle(root, dist) {
  const src = path.join(root, 'src')
  const entry = path.join(src, 'sdk/index.ts')
  const program = ts.createProgram([entry], {
    target:ts.ScriptTarget.ES2022, module:ts.ModuleKind.ESNext, moduleResolution:ts.ModuleResolutionKind.Bundler,
    strict:true, skipLibCheck:true, types:['vite/client'], resolveJsonModule:true,
    rootDir:src, declaration:true, emitDeclarationOnly:true, noEmitOnError:true,
  })
  const diagnostics = ts.getPreEmitDiagnostics(program)
  if (diagnostics.length) throw Error(ts.formatDiagnosticsWithColorAndContext(diagnostics, {
    getCurrentDirectory:() => root, getCanonicalFileName:name => name, getNewLine:() => '\n',
  }))

  const declarations = new Map()
  program.emit(undefined, (file, content) => declarations.set(path.normalize(file), content))
  const sourceFiles = program.getSourceFiles().map(s => path.resolve(s.fileName)).filter(f => f.startsWith(src + path.sep))
  if (sourceFiles.some(f => /[\\/]workbench[\\/]|\.tsx$/.test(f))) throw Error('SDK source graph includes the workbench')

  await build({
    root, configFile:false, publicDir:false, base:'./', logLevel:'warn',
    // Pin class-field semantics so the shipped source builds identically outside the workbench tsconfig.
    esbuild:{tsconfigRaw:{compilerOptions:{target:'ES2022', useDefineForClassFields:true}}},
    resolve:{conditions:['onnxruntime-web-use-extern-wasm','module','browser','production']},
    plugins:[{
      // The public SDK always resolves LUTs using its asset directory. Strip the workbench's
      // Vite-only payload globs so repository and unpacked source produce the same bundle.
      name:'sdk-lut-files', enforce:'pre',
      transform(source, id) {
        if (!id.replaceAll('\\','/').endsWith('/src/color/library/importer/importAsset.ts')) return
        const ast = ts.createSourceFile(id, source, ts.ScriptTarget.Latest, true)
        const replacements = []
        function visit(node) {
          if (ts.isCallExpression(node) && node.expression.getText(ast) === 'import.meta.glob'
            && ts.isStringLiteral(node.arguments[0]) && node.arguments[0].text.startsWith('../assets/data/')) {
            replacements.push([node.getStart(ast), node.end])
          } else ts.forEachChild(node, visit)
        }
        visit(ast)
        for (const [start, end] of replacements.reverse()) source = source.slice(0,start) + '({})' + source.slice(end)
        return source
      },
    }],
    build:{outDir:dist, emptyOutDir:true, target:'es2022', minify:'esbuild', sourcemap:false,
      lib:{entry, formats:['es'], fileName:() => 'index.js'},
      rollupOptions:{output:{chunkFileNames:'chunks/[name]-[hash].js'}}},
  })

  // Deliver just the declarations reachable from the public signature, preserving relative imports.
  const pending = [path.join(src, 'sdk/index.d.ts')]
  const seen = new Set()
  while (pending.length) {
    const file = pending.pop()
    if (seen.has(file)) continue
    seen.add(file)
    let content = declarations.get(file)
    if (content === undefined) throw Error('Missing declaration ' + file)
    const imports = ts.preProcessFile(content).importedFiles
    for (const item of imports.reverse()) {
      if (!item.fileName.startsWith('.')) continue
      const base = path.resolve(path.dirname(file), item.fileName)
      const dep = [base.replace(/\.js$/, '') + '.d.ts', path.join(base, 'index.d.ts')].find(f => declarations.has(f))
      if (!dep) throw Error('Unresolved declaration import ' + item.fileName + ' in ' + file)
      pending.push(dep)
      // Standard ESM extensions also resolve under NodeNext/Node16 TypeScript consumers.
      let specifier = path.relative(path.dirname(file), dep).replaceAll('\\','/').replace(/\.d\.ts$/, '.js')
      if (!specifier.startsWith('.')) specifier = './' + specifier
      content = content.slice(0, item.pos + 1) + specifier + content.slice(item.end + 1)
    }
    const target = path.join(dist, 'types', path.relative(src, file))
    await mkdir(path.dirname(target), {recursive:true})
    await writeFile(target, content)
  }
  await writeFile(path.join(dist, 'index.d.ts'), "export * from './types/sdk/index.js'\n")
  return sourceFiles
}

if (process.argv[1] && pathToFileURL(path.resolve(process.argv[1])).href === import.meta.url) {
  await bundle(process.cwd(), path.resolve('dist'))
}
