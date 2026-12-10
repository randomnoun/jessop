package com.randomnoun.common.jessop;

/* (c) 2016 randomnoun. All Rights Reserved. This work is licensed under a
 * BSD Simplified License. ( http://www.randomnoun.com/bsd-simplified.html ) 
 */

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.Reader;
import java.io.StringReader;

import javax.script.AbstractScriptEngine;
import javax.script.Bindings;
import javax.script.Compilable;
import javax.script.CompiledScript;
import javax.script.ScriptContext;
import javax.script.ScriptEngine;
import javax.script.ScriptEngineFactory;
import javax.script.ScriptEngineManager;
import javax.script.ScriptException;
import javax.script.SimpleBindings;

import org.apache.log4j.Logger;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.EnvironmentAccess;
import org.graalvm.polyglot.HostAccess;
import org.graalvm.polyglot.PolyglotAccess;
import org.graalvm.polyglot.io.IOAccess;

import com.oracle.truffle.js.scriptengine.GraalJSScriptEngine;

import com.randomnoun.common.jessop.engine.graaljs.GraalJsBindingsConverter;
import com.randomnoun.common.jessop.lang.JavascriptJessopScriptBuilder;

/** The jessop ScriptEngine class.
 * 
 * @author knoxg
 */
public class JessopScriptEngine extends AbstractScriptEngine implements Compilable {

	/** Logger instance for this class */
	Logger logger = Logger.getLogger(JessopScriptEngine.class);

	/** ScriptEngineFactory that created this class */
	ScriptEngineFactory factory;

	/** If set during compile(), holds the externally-provided polyglot Engine so that
	 * closeTargetEngine() knows not to close it. */
	private Engine graalEngine;
	
    /** Reserved key for a named value that identifies the initial language used for jessop scripts.
     * If not set, will default to 'javascript'
     */
	public static final String JESSOP_LANGUAGE = "com.randommoun.common.jessop.language";
	
	/** Default value for the JESSOP_LANGUAGE key; has the value "javascript" */
	public static final String JESSOP_DEFAULT_LANGUAGE = "javascript";
	
    /** Reserved key for a named value that identifies the initial ScriptEngine used for jessop scripts.
     * If not set, will use the default engine for the default language.
     */
	public static final String JESSOP_ENGINE = "com.randommoun.common.jessop.engine";

	/** Default value for the JESSOP_ENGINE key; has the value "graal-js" */
	public static final String JESSOP_DEFAULT_ENGINE = "graal-js";
	
	
    /** Reserved key for a named value that sets the initial exception converter.
     * If not set, will use the default converter for the default language
     */
	public static final String JESSOP_EXCEPTION_CONVERTER = "com.randommoun.common.jessop.exceptionConverter";

	/** Default value for the JESSOP_EXCEPTION_CONVERTER key; has the value null */
	public static String JESSOP_DEFAULT_EXCEPTION_CONVERTER = "com.randomnoun.common.jessop.engine.graaljs.GraalJsExceptionConverter";

    /** Reserved key for a named value that sets the initial bindings converter.
     * If not set, will use the default converter for the default language
     */
	public static final String JESSOP_BINDINGS_CONVERTER = "com.randommoun.common.jessop.bindingsConverter";

	/** Default value for the JESSOP_EXCEPTION_CONVERTER key; has the value null */
	// so this isn't final any more, since it might change depending on what's on the classpath
	public static String JESSOP_DEFAULT_BINDINGS_CONVERTER = "com.randomnoun.common.jessop.engine.graaljs.GraalJsBindingsConverter";

	static {
		JavascriptJessopScriptBuilder jjsb = new JavascriptJessopScriptBuilder(); 
		JESSOP_DEFAULT_BINDINGS_CONVERTER = jjsb.getDefaultBindingsConverterClassName();
		JESSOP_DEFAULT_EXCEPTION_CONVERTER = jjsb.getDefaultExceptionConverterClassName();
	}
	
	
    /** Reserved key for a named value that controls whether the target script is compiled
     * (providing the target engine allows it).
     * If not set, will default to 'false'.
     */
	public static final String JESSOP_COMPILE_TARGET = "com.randommoun.common.jessop.compileTarget";

	/** Default value for the JESSOP_COMPILE_TARGET key; has the value "false" */
	public static final String JESSOP_DEFAULT_COMPILE_TARGET = "false";

	
    /** Reserved key for a named value that controls whether the target script 
     * will have EOLs suppressed after scriptlets that appear at the end of a line.
     * If not set, will default to 'false'.
     */
	public static final String JESSOP_SUPPRESS_EOL = "com.randommoun.common.jessop.suppressEol";

	/** Default value for the JESSOP_SUPPRESS_EOL key; has the value "false" */
	public static final String JESSOP_DEFAULT_SUPPRESS_EOL = "false";

    /** Reserved key for a named value that provides a shared {@code org.graalvm.polyglot.Engine}
     * instance. If set, the jessop engine will create new Contexts within this Engine rather than
     * creating a new Engine per evaluation. The caller is responsible for closing this Engine.
     */
	public static final String JESSOP_GRAAL_ENGINE = "com.randomnoun.common.jessop.graalEngine";

    /** Reserved key for a named value that provides an {@code org.graalvm.polyglot.HostAccess} policy for graaljs scripts.
     *
     * <p>If not set, the {@link #DEFAULT_GRAAL_HOST_ACCESS} policy is used.
     *
     * <p>If set to <code>HostAccess.ALL</code>, the script is trusted: it has unrestricted access to the host JVM 
     * ( any class can be looked up via <code>Java.type()</code>, IO, threads etc are allowed, and the 'polyglot.js.allowAllAccess' 
     * binding is set ), and jessop declarations can select any language, engine or converter class. 
     * This was the behaviour of jessop prior to 2.1.0, and is only suitable for trusted scripts. 
     * Non-graaljs engines ( e.g. for the java, lua, python, ruby and lisp languages ) can only be used by trusted scripts, 
     * since they can't enforce a HostAccess policy.
     *
     * <p>Otherwise, scripts are restricted, and are evaluated in a graaljs Context which:
     * <ul>
     * <li>uses the HostAccess policy
     * <li>does not allow host class lookup ( <code>Java.type()</code> ) or host class loading
     * <li>does not allow IO, process creation, thread creation, native access, polyglot access or environment access
     * <li>does not have the 'polyglot.js.allowAllAccess' binding set ( and any other 'polyglot.*' bindings are removed )
     * </ul>
     * and the script's jessop declaration cannot change the language, engine, exceptionConverter or bindingsConverter.
     *
     * <p>Note that graalvm requires every Context created on the same polyglot Engine to use the same HostAccess instance,
     * so if this is used together with {@link #JESSOP_GRAAL_ENGINE}, that Engine should only be used with this policy,
     * and the same HostAccess instance should be supplied each time.
     *
     * <p>Note also that graaljs ignores this policy if the <code>graaljs.insecure-scriptengine-access</code> system property is set.
     */
	public static final String JESSOP_GRAAL_HOST_ACCESS = "com.randomnoun.common.jessop.graalHostAccess";

	/** Returns a HostAccess.Builder suitable for creating a restricted {@link #JESSOP_GRAAL_HOST_ACCESS} policy.
	 *
	 * <p>The builder is based on <code>HostAccess.EXPLICIT</code> ( only members annotated with <code>@HostAccess.Export</code>
	 * are accessible ), and also allows the <code>out.write(String)</code> method used by the javascript generated by jessop.
	 * Callers can add further permissions before building the policy.
	 *
	 * @return a HostAccess.Builder
	 */
	public static HostAccess.Builder newGraalHostAccessBuilder() {
		try {
			return HostAccess.newBuilder(HostAccess.EXPLICIT)
				.allowAccess(PrintWriter.class.getMethod("write", String.class));
		} catch (NoSuchMethodException e) {
			throw new IllegalStateException("Could not find PrintWriter.write(String)", e);
		}
	}
	
	/** The HostAccess policy used when {@link #JESSOP_GRAAL_HOST_ACCESS} is not set.
	 * 
	 * <p>This is {@link #newGraalHostAccessBuilder()}, with array, list, map, iterable and iterator element access allowed.
	 * 
	 * <p>This is a single instance, since graalvm requires every Context created on the same polyglot Engine to use 
	 * the same HostAccess instance.
	 */
	public static final HostAccess DEFAULT_GRAAL_HOST_ACCESS = newGraalHostAccessBuilder()
		.allowArrayAccess(true)
		.allowListAccess(true)
		.allowMapAccess(true)
		.allowIterableAccess(true)
		.allowIteratorAccess(true)
		.build();

	/** Returns true if the supplied engine name is one of the graaljs engines that jessop can configure.
	 *
	 * @param engineName engine name
	 * @return true if the engine name is one of the graaljs engines that jessop can configure.
	 */
	public static boolean isGraalJsEngine(String engineName) {
		return "graalEngine".equals(engineName) || "graal-js".equals(engineName) || "graal.js".equals(engineName);
	}

	/** Create a Context.Builder for a graaljs Context
	 *
	 * @param polyglotEngine the polyglot Engine that the Context will be created in
	 * @param hostAccess if null, the Context will have unrestricted host access ( HostAccess.ALL, host class lookup etc ). If non-null, the Context will use this
	 *   host access policy and will have all other privileges removed.
	 *
	 * @return a Context.Builder
	 */
	private static Context.Builder newContextBuilder(Engine polyglotEngine, HostAccess hostAccess) {
		Context.Builder builder = Context.newBuilder("js").engine(polyglotEngine);
		if (hostAccess == null) {
			builder.allowHostAccess(HostAccess.ALL)
				.allowHostClassLookup(s -> true);
		} else {
			builder.allowHostAccess(hostAccess)
				.allowHostClassLookup(s -> false)
				.allowHostClassLoading(false)
				.allowIO(IOAccess.NONE)
				.allowCreateProcess(false)
				.allowCreateThread(false)
				.allowNativeAccess(false)
				.allowPolyglotAccess(PolyglotAccess.NONE)
				.allowEnvironmentAccess(EnvironmentAccess.NONE);
		}
		return builder;
	}


	// so I guess we implement this twice then
	// let's always compile it if we can
	
	/** {@inheritDoc} */
	@Override
	public Object eval(String script, ScriptContext context) throws ScriptException {
		CompiledScript cscript = compile(script);
		try {
			return cscript.eval(context);
		} finally {
			closeTargetEngine(cscript.getEngine());
		}
	}

	/** {@inheritDoc} */
	@Override
	public Object eval(Reader reader, ScriptContext context) throws ScriptException {
		CompiledScript cscript = compile(reader);
		try {
			return cscript.eval(context);
		} finally {
			closeTargetEngine(cscript.getEngine());
		}
	}

	// if the user doesn't supply a context, we evaluate it with a null context (not the default context)
	// the JessopCompiledScript will then use the appropriate language's default context instead
	
	/** {@inheritDoc} */
	@Override
	public Object eval(String script) throws ScriptException {
        return eval(script, (ScriptContext) null);
    }

	/** {@inheritDoc} */
	@Override
	public Object eval(Reader reader) throws ScriptException {
        return eval(reader, (ScriptContext) null);
    }

	private void closeTargetEngine(ScriptEngine targetEngine) {
		if (targetEngine instanceof GraalJSScriptEngine) {
			GraalJSScriptEngine graalJsEngine = (GraalJSScriptEngine) targetEngine;
			Engine polyglotEngine = graalJsEngine.getPolyglotContext().getEngine();
			graalJsEngine.close();
			if (this.graalEngine == null) {
				polyglotEngine.close();
			}
		} else if (targetEngine instanceof AutoCloseable) {
			try { ((AutoCloseable) targetEngine).close(); } catch (Exception e) { /* ignore */ }
		}
	}

	/** {@inheritDoc} */
	@Override
	public Bindings createBindings() {
		return new SimpleBindings();
	}

	/** {@inheritDoc} */
	@Override
	public ScriptEngineFactory getFactory() {
		if (factory != null) {
			return factory;
		} else {
			return new JessopScriptEngineFactory();
		}
	}
	
	// package private; called by ScriptEngineFactory only
	void setEngineFactory(ScriptEngineFactory fac) {
		factory = fac;
	}

	@Override
	/** {@inheritDoc} */
	public CompiledScript compile(String script) throws ScriptException {
		return compile(new StringReader(script));
	}

	/** {@inheritDoc} */
	@Override
	public CompiledScript compile(Reader script) throws ScriptException {
		try {
			// if (initialLanguage == null) { initialLanguage = "javascript"; }

			JessopDeclarations declarations = new JessopDeclarations();
			// jessop defaults
			declarations.setEngine(JESSOP_DEFAULT_ENGINE);
			declarations.setExceptionConverter(JESSOP_DEFAULT_EXCEPTION_CONVERTER);
			declarations.setBindingsConverter(JESSOP_DEFAULT_BINDINGS_CONVERTER);
			declarations.setCompileTarget(Boolean.valueOf(JESSOP_DEFAULT_COMPILE_TARGET));
			declarations.setSuppressEol(Boolean.valueOf(JESSOP_DEFAULT_SUPPRESS_EOL));

			// ScriptEngine defaults
			String filename = (String) get(ScriptEngine.FILENAME);
			String initialLanguage = (String) get(JessopScriptEngine.JESSOP_LANGUAGE);
			String initialEngine = (String) get(JessopScriptEngine.JESSOP_ENGINE);
			String initialExceptionConverter = (String) get(JessopScriptEngine.JESSOP_EXCEPTION_CONVERTER);
			String initialBindingsConverter = (String) get(JessopScriptEngine.JESSOP_BINDINGS_CONVERTER);
			String initialCompileTarget = (String) get(JessopScriptEngine.JESSOP_COMPILE_TARGET);
			String initialSuppressEol = (String) get(JessopScriptEngine.JESSOP_SUPPRESS_EOL);
			if (initialLanguage==null) { initialLanguage = JESSOP_DEFAULT_LANGUAGE; }
			if (filename!=null) { declarations.setFilename(filename); }
			if (initialEngine!=null) { declarations.setEngine(initialEngine); }
			if (initialExceptionConverter!=null) { declarations.setExceptionConverter(initialExceptionConverter); }
			if (initialBindingsConverter!=null) { declarations.setBindingsConverter(initialBindingsConverter); }
			if (initialCompileTarget!=null) { declarations.setCompileTarget(Boolean.valueOf(initialCompileTarget)); }
			if (initialSuppressEol!=null) { declarations.setSuppressEol(Boolean.valueOf(initialSuppressEol)); }

			Object hostAccessObj = get(JessopScriptEngine.JESSOP_GRAAL_HOST_ACCESS);
			if (hostAccessObj != null && !(hostAccessObj instanceof HostAccess)) {
				throw new ScriptException(JESSOP_GRAAL_HOST_ACCESS + " attribute must be an org.graalvm.polyglot.HostAccess");
			}
			// scripts are restricted unless the caller has explicitly supplied HostAccess.ALL. 
			// hostAccess is null for trusted scripts
			HostAccess hostAccess = hostAccessObj == null ? DEFAULT_GRAAL_HOST_ACCESS : 
				(hostAccessObj == HostAccess.ALL ? null : (HostAccess) hostAccessObj);
			if (hostAccess != null) {
				// the host access policy can only be enforced by the graaljs engines and bindings converter
				if (!JESSOP_DEFAULT_LANGUAGE.equals(initialLanguage) ||
					!isGraalJsEngine(declarations.getEngine()) ||
					!JESSOP_DEFAULT_BINDINGS_CONVERTER.equals(declarations.getBindingsConverter()) ||
					!(declarations.getExceptionConverter() == null || JESSOP_DEFAULT_EXCEPTION_CONVERTER.equals(declarations.getExceptionConverter())))
				{
					throw new ScriptException("Restricted jessop scripts can only use the default javascript language, graaljs engine and converters; set " + 
						JESSOP_GRAAL_HOST_ACCESS + " to HostAccess.ALL for trusted scripts in other languages");
				}
				declarations.setRestricted(true);
			}

			ByteArrayOutputStream baos = new ByteArrayOutputStream(); 
			PrintWriter pw = new PrintWriter(baos);
		    // new JavascriptJessopScriptBuilder(); // default for now
			JessopScriptBuilder jsb = ((JessopScriptEngineFactory) getFactory()).getJessopScriptBuilderForLanguage(initialLanguage);
			jsb.setPrintWriter(pw);
			Tokeniser t = new Tokeniser(this, jsb);
			jsb.setTokeniserAndDeclarations(t, declarations);
			
			// tokenise the script
			int ch = script.read();
			while (ch!=-1) {
				t.parseChar((char) ch);
				ch = script.read();
			}
			t.parseEndOfFile();
			pw.flush();
			
			// get the output from the PrintWriter
			String newScript = baos.toString();
			
			// the final JSB contains the final declarations that were in effect 
			declarations = t.jsb.getDeclarations();
			
			// get this from the jessop declaration eventally, but for now:
			// if the underlying engine supports compilation, then compile that here, otherwise just store the source
			ScriptEngine engine;
			if ("graalEngine".equals(declarations.engine)) {
				Object graalEngineObj = get(JESSOP_GRAAL_ENGINE);
				if (!(graalEngineObj instanceof Engine)) {
					throw new ScriptException("engine 'graalEngine' requires a " + JESSOP_GRAAL_ENGINE + " attribute");
				}
				Engine polyglotEngine = (Engine) graalEngineObj;
				this.graalEngine = polyglotEngine;
				engine = GraalJSScriptEngine.create(polyglotEngine, newContextBuilder(polyglotEngine, hostAccess));
			} else if ("graal-js".equals(declarations.engine) || "graal.js".equals(declarations.engine)) {
				Engine polyglotEngine = Engine.newBuilder()
					.option("engine.WarnInterpreterOnly", "false")
					.build();
				this.graalEngine = null;
				engine = GraalJSScriptEngine.create(polyglotEngine, newContextBuilder(polyglotEngine, hostAccess));
			} else if (hostAccess != null) {
				// should have been caught when processing declarations
				throw new ScriptException("java.scriptx engine '" + declarations.engine + "' cannot be used in restricted scripts");
			} else {
				engine = new ScriptEngineManager().getEngineByName(declarations.engine);
			}
			if (engine==null) {
				throw new ScriptException("java.scriptx engine '" + declarations.engine + "' not found");
			}
			
			JessopBindingsConverter jbc = null;
			if (hostAccess != null) {
				// don't add the polyglot.js.allowAllAccess binding, and remove any that the caller has supplied
				jbc = new GraalJsBindingsConverter(false);
			} else if (declarations.bindingsConverter !=null && !declarations.bindingsConverter.equals("")) {
				try {
					jbc = (JessopBindingsConverter) 
						Class.forName(declarations.bindingsConverter).newInstance();
				} catch (Exception e) {
					throw (ScriptException) new ScriptException(
					  "bindingsConverter '" + declarations.bindingsConverter + "' not loaded").initCause(e);
				}
			}
			
			JessopExceptionConverter jec = null;
			if (declarations.exceptionConverter!=null && !declarations.exceptionConverter.equals("")) {
				try {
					jec = (JessopExceptionConverter) 
						Class.forName(declarations.exceptionConverter).newInstance();
				} catch (Exception e) {
					throw (ScriptException) new ScriptException(
					  "exceptionConverter '" + declarations.exceptionConverter + "' not loaded").initCause(e);
				}
			}
			 
			// com.sun.script.javascript.RhinoScriptEngine m = (com.sun.script.javascript.RhinoScriptEngine) engine;
			// the newScript is compiled here, if the engine supports it
			return new JessopCompiledScript(engine, declarations.isCompileTarget(), 
				declarations.getFilename(), newScript, jec, jbc);
			
		} catch (IOException ioe) {
			throw new ScriptException(ioe);
		}
		
		
		
	}
}
