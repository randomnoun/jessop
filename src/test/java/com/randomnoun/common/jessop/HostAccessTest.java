package com.randomnoun.common.jessop;

/* (c) 2016 randomnoun. All Rights Reserved. This work is licensed under a
 * BSD Simplified License. ( http://www.randomnoun.com/bsd-simplified.html )
 */

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.script.Bindings;
import javax.script.ScriptContext;
import javax.script.ScriptEngine;
import javax.script.ScriptEngineManager;
import javax.script.ScriptException;

import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.HostAccess;

import junit.framework.TestCase;

/** Tests for the {@link JessopScriptEngine#JESSOP_GRAAL_HOST_ACCESS} policy
 *
 * @author knoxg
 */
public class HostAccessTest extends TestCase {

	public static class Helper {
		@HostAccess.Export
		public String format(Object o) { return "[" + o + "]"; }

		public String notExported() { return "should not be callable"; }
	}

	/** Reaches java.lang.System via reflection, starting from any host object */
	private static final String REFLECTION_ESCAPE =
		"<% function find(cls, name, n) { var ms = cls.getMethods(); for (var i = 0; i < ms.length; i++) { if (ms[i].getName() == name && ms[i].getParameterCount() == n) return ms[i]; } } %>" +
		"<%= find(find(list.getClass().getClass(), 'forName', 1).invoke(null, 'java.lang.System'), 'getProperty', 1).invoke(null, 'java.version') %>";

	/** How the jessop engine is configured */
	enum Mode { 
		/** JESSOP_GRAAL_HOST_ACCESS not set; should use JessopScriptEngine.DEFAULT_GRAAL_HOST_ACCESS */ 
		DEFAULT, 
		/** JESSOP_GRAAL_HOST_ACCESS set to a caller-supplied restricted policy */
		POLICY, 
		/** JESSOP_GRAAL_HOST_ACCESS set to HostAccess.ALL */
		UNRESTRICTED 
	}
	
	/** graalvm requires every Context on a shared Engine to use the same HostAccess instance, so use one Engine per mode */
	private static final Map<Mode, Engine> engines = new HashMap<>();
	static {
		for (Mode m : Mode.values()) {
			engines.put(m, Engine.newBuilder().option("engine.WarnInterpreterOnly", "false").build());
		}
	}
	private static final HostAccess POLICY = JessopScriptEngine.newGraalHostAccessBuilder().allowListAccess(true).allowMapAccess(true).build();

	private static final String[] ENGINE_NAMES = new String[] { null, "graal-js", "graalEngine" };
	
	private String eval(String jessop, Mode mode, String engineName) throws ScriptException {
		ScriptEngine engine = new ScriptEngineManager().getEngineByName("jessop");
		ScriptContext context = engine.getContext();
		if (engineName != null) {
			context.setAttribute(JessopScriptEngine.JESSOP_ENGINE, engineName, ScriptContext.ENGINE_SCOPE);
			if ("graalEngine".equals(engineName)) {
				context.setAttribute(JessopScriptEngine.JESSOP_GRAAL_ENGINE, engines.get(mode), ScriptContext.ENGINE_SCOPE);
			}
		}
		if (mode == Mode.POLICY) {
			context.setAttribute(JessopScriptEngine.JESSOP_GRAAL_HOST_ACCESS, POLICY, ScriptContext.ENGINE_SCOPE);
		} else if (mode == Mode.UNRESTRICTED) {
			context.setAttribute(JessopScriptEngine.JESSOP_GRAAL_HOST_ACCESS, HostAccess.ALL, ScriptContext.ENGINE_SCOPE);
		}
		Bindings b = engine.getBindings(ScriptContext.ENGINE_SCOPE);
		// callers have historically set this; it must not re-enable access in restricted scripts
		b.put("polyglot.js.allowAllAccess", true);
		b.put("helper", new Helper());
		b.put("list", new ArrayList<>(List.of("a", "b")));
		Map<String, Object> map = new HashMap<>();
		map.put("k", "v");
		b.put("map", map);
		StringWriter sw = new StringWriter();
		context.setWriter(new PrintWriter(sw));
		engine.eval(jessop, context);
		return sw.toString();
	}

	private void assertBlocked(String jessop, Mode mode, String engineName) {
		try {
			String result = eval(jessop, mode, engineName);
			fail("expected '" + jessop + "' to be blocked in mode " + mode + ", engine " + engineName + ", but returned '" + result + "'");
		} catch (ScriptException se) {
			// expected
		}
	}

	private static final String[] HOST_ACCESS_ATTEMPTS = new String[] {
		"<%= Java.type('java.lang.System').getProperty('java.version') %>",
		"<%= Java.type('java.lang.Runtime').getRuntime() %>",
		"<%= helper.getClass() %>",
		"<%= out.getClass() %>",
		"<%= list.getClass() %>",
		"<%= helper.notExported() %>",
		"<%= Polyglot.eval('js', '1') %>",
		"<%= load('/etc/passwd') %>",
		"<%= [][\"constructor\"][\"constructor\"](\"return Java.type('java.lang.System')\")() %>",
		REFLECTION_ESCAPE,
	};

	private static final String[] DECLARATION_ATTEMPTS = new String[] {
		"<%@ jessop engine=\"beanshell\" %><%= 1 %>",
		"<%@ jessop engine=\"jython\" %><%= 1 %>",
		"<%@ jessop language=\"java\" %><%= 1 %>",
		"<%@ jessop language=\"lua\" %><%= 1 %>",
		"<%@ jessop exceptionConverter=\"java.lang.Object\" %><%= 1 %>",
		"<%@ jessop bindingsConverter=\"java.lang.Object\" %><%= 1 %>",
		// the host access attribute can't be set from a declaration
		"<%@ jessop graalHostAccess=\"ALL\" com.randomnoun.common.jessop.graalHostAccess=\"ALL\" %><%= Java.type('java.lang.System') %>",
	};

	public void testUnrestrictedOptOut() throws ScriptException {
		// the pre-2.1.0 behaviour, for trusted scripts
		String version = System.getProperty("java.version");
		for (String engineName : ENGINE_NAMES) {
			assertEquals(version, eval("<%= Java.type('java.lang.System').getProperty('java.version') %>", Mode.UNRESTRICTED, engineName));
			assertEquals(version, eval(REFLECTION_ESCAPE, Mode.UNRESTRICTED, engineName));
			assertEquals("should not be callable", eval("<%= helper.notExported() %>", Mode.UNRESTRICTED, engineName));
		}
		// other languages are allowed ( lua writes to stdout rather than the context writer, so just check it evaluates )
		eval("<%@ jessop language=\"lua\" %><%= 1 %>", Mode.UNRESTRICTED, null);
	}
	
	public void testOnlyHostAccessAllIsUnrestricted() throws ScriptException {
		// a policy derived from HostAccess.ALL still runs restricted ( no Java.type(), declarations checked ), 
		// so callers can't accidentally get the trusted behaviour
		HostAccess derived = HostAccess.newBuilder(HostAccess.ALL).build();
		ScriptEngine engine = new ScriptEngineManager().getEngineByName("jessop");
		engine.put(JessopScriptEngine.JESSOP_GRAAL_HOST_ACCESS, derived);
		try {
			engine.eval("<%= Java.type('java.lang.System') %>");
			fail("expected exception");
		} catch (ScriptException se) {
			// expected
		}
	}

	public void testHostAccessMustBeHostAccess() {
		ScriptEngine engine = new ScriptEngineManager().getEngineByName("jessop");
		engine.put(JessopScriptEngine.JESSOP_GRAAL_HOST_ACCESS, "ALL");
		try {
			engine.eval("<%= 1 %>");
			fail("expected exception");
		} catch (ScriptException se) {
			// expected
		}
	}

	public void testRestrictedTemplatesStillWork() throws ScriptException {
		for (Mode mode : new Mode[] { Mode.DEFAULT, Mode.POLICY }) {
			for (String engineName : ENGINE_NAMES) {
				assertEquals("a 2 b", eval("a <%= 1+1 %> b", mode, engineName));
				assertEquals("yes", eval("<% if (1 > 0) { %>yes<% } else { %>no<% } %>", mode, engineName));
				assertEquals("[42]", eval("<%= helper.format(42) %>", mode, engineName));
				assertEquals("b 2 v", eval("<%= list[1] %> <%= list.length %> <%= map.k %>", mode, engineName));
				assertEquals("ok", eval("<%@ jessop language=\"javascript\" engine=\"graal-js\" suppressEol=\"true\" %>ok", mode, engineName));
			}
		}
	}

	public void testRestrictedByDefault() {
		for (String engineName : ENGINE_NAMES) {
			for (String attempt : HOST_ACCESS_ATTEMPTS) {
				assertBlocked(attempt, Mode.DEFAULT, engineName);
			}
		}
		for (String attempt : DECLARATION_ATTEMPTS) {
			assertBlocked(attempt, Mode.DEFAULT, null);
		}
	}

	public void testRestrictedByPolicy() {
		for (String engineName : ENGINE_NAMES) {
			for (String attempt : HOST_ACCESS_ATTEMPTS) {
				assertBlocked(attempt, Mode.POLICY, engineName);
			}
		}
		for (String attempt : DECLARATION_ATTEMPTS) {
			assertBlocked(attempt, Mode.POLICY, "graalEngine");
		}
	}

	public void testRestrictedRejectsNonGraalEngine() {
		assertBlocked("<%= 1 %>", Mode.DEFAULT, "jython");
		assertBlocked("<%= 1 %>", Mode.POLICY, "jython");
	}
	
	public void testRestrictedRejectsNonJavascriptLanguage() {
		ScriptEngine engine = new ScriptEngineManager().getEngineByName("jessop");
		engine.put(JessopScriptEngine.JESSOP_LANGUAGE, "lua");
		try {
			engine.eval("<%= 1 %>");
			fail("expected exception");
		} catch (ScriptException se) {
			// expected
		}
	}

}
